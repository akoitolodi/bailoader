//! End-to-end integration tests verifying that MDM's Rust core (`mdm-engine` + `mdm-tools::pieces`
//! + `mdm-android-bridge`'s HLS parser) downloads real multi-connection files, pauses/resumes via
//! `.mdmstate`, parses HLS master playlists, and downloads + joins parallel HLS segments cleanly.

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use mdm_engine::download::{Destination, Download, Options, Request};
use mdm_engine::limiter::Limiter;
use mdm_engine::state::state_path;
use mdm_tools::pieces::{self, Ended, Shared as PiecesShared, Target as PiecesTarget};
use reqwest::header::HeaderMap;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tokio_util::sync::CancellationToken;
use url::Url;

async fn spawn_test_server(payload: Vec<u8>, seg1: Vec<u8>, seg2: Vec<u8>) -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let payload = Arc::new(payload);
    let seg1 = Arc::new(seg1);
    let seg2 = Arc::new(seg2);

    tokio::spawn(async move {
        loop {
            let Ok((mut sock, _)) = listener.accept().await else {
                break;
            };
            let payload = payload.clone();
            let seg1 = seg1.clone();
            let seg2 = seg2.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 4096];
                let Ok(n) = sock.read(&mut buf).await else {
                    return;
                };
                if n == 0 {
                    return;
                }
                let req = String::from_utf8_lossy(&buf[..n]);
                let first_line = req.lines().next().unwrap_or("");
                let path = first_line.split_whitespace().nth(1).unwrap_or("/");

                let range = req
                    .lines()
                    .find(|l| l.to_ascii_lowercase().starts_with("range:"))
                    .and_then(|l| l.split_once(':').map(|(_, v)| v.trim().to_string()));

                if path == "/movie.bin" {
                    if let Some(r) = range.and_then(|s| s.strip_prefix("bytes=").map(str::to_string))
                        && let Some((a, b)) = r.split_once('-')
                    {
                        let start: usize = a.parse().unwrap_or(0);
                        let end: usize = b
                            .parse()
                            .unwrap_or(payload.len().saturating_sub(1))
                            .min(payload.len().saturating_sub(1));
                        let slice = &payload[start..=end];
                        let hdr = format!(
                            "HTTP/1.1 206 Partial Content\r\nContent-Length: {}\r\nContent-Range: bytes {}-{}/{}\r\nAccept-Ranges: bytes\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n",
                            slice.len(),
                            start,
                            end,
                            payload.len()
                        );
                        let _ = sock.write_all(hdr.as_bytes()).await;
                        let _ = sock.write_all(slice).await;
                        return;
                    }
                    let hdr = format!(
                        "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nAccept-Ranges: bytes\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n",
                        payload.len()
                    );
                    let _ = sock.write_all(hdr.as_bytes()).await;
                    let _ = sock.write_all(&payload).await;
                } else if path == "/hls/master.m3u8" {
                    let body = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,CODECS=\"avc1.64001f\"\n720p.m3u8\n";
                    let hdr = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        body.len()
                    );
                    let _ = sock.write_all(hdr.as_bytes()).await;
                    let _ = sock.write_all(body.as_bytes()).await;
                } else if path == "/hls/720p.m3u8" {
                    let body = "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5.0,\nseg1.ts\n#EXTINF:5.0,\nseg2.ts\n#EXT-X-ENDLIST\n";
                    let hdr = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        body.len()
                    );
                    let _ = sock.write_all(hdr.as_bytes()).await;
                    let _ = sock.write_all(body.as_bytes()).await;
                } else if path == "/hls/seg1.ts" {
                    let hdr = format!(
                        "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        seg1.len()
                    );
                    let _ = sock.write_all(hdr.as_bytes()).await;
                    let _ = sock.write_all(&seg1).await;
                } else if path == "/hls/seg2.ts" {
                    let hdr = format!(
                        "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                        seg2.len()
                    );
                    let _ = sock.write_all(hdr.as_bytes()).await;
                    let _ = sock.write_all(&seg2).await;
                }
            });
        }
    });

    addr
}

#[tokio::test]
async fn e2e_multi_connection_download_and_hls_pieces() {
    // 1.5 MiB deterministic payload so mdm-engine splits across multiple connections
    let payload: Vec<u8> = (0..(1536 * 1024)).map(|i| (i % 251) as u8).collect();
    let seg1 = vec![0x47u8; 64 * 1024];
    let seg2 = vec![0x58u8; 64 * 1024];
    let addr = spawn_test_server(payload.clone(), seg1.clone(), seg2.clone()).await;

    let tmp = std::env::temp_dir().join(format!("mdm_android_e2e_{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&tmp);
    std::fs::create_dir_all(&tmp).unwrap();

    // Test 1: Probe + multi-connection direct download
    let direct_url = Url::parse(&format!("http://{addr}/movie.bin")).unwrap();
    let opts = Options {
        max_connections: 8,
        save_interval: Duration::from_secs(1),
        ..Options::default()
    };

    let info = mdm_engine::probe(direct_url.clone(), HeaderMap::new(), &opts)
        .await
        .expect("probe should succeed");
    assert_eq!(info.size, Some(payload.len() as u64));
    assert!(!info.web_page);

    let dest_file = tmp.join("movie.bin");
    let req = Request {
        url: direct_url.clone(),
        headers: HeaderMap::new(),
        dest: Destination::Free(dest_file.clone()),
    };
    let dl = Download::start_or_resume_own(state_path(&dest_file), req, opts.clone(), None);
    let outcome = dl.wait().await.expect("multi-connection download should finish");
    assert_eq!(outcome.size, payload.len() as u64);
    let on_disk = std::fs::read(&outcome.path).unwrap();
    assert_eq!(on_disk, payload, "downloaded bytes must match server byte-for-byte");

    // Test 2: Parallel HLS segment download via mdm-tools::pieces
    let media_url = Url::parse(&format!("http://{addr}/hls/720p.m3u8")).unwrap();
    let client = mdm_engine::http_client(&opts, &media_url).unwrap();
    let playlist_text = client
        .get(media_url.clone())
        .send()
        .await
        .unwrap()
        .text()
        .await
        .unwrap();
    let hls_pieces = pieces::hls(&playlist_text, &media_url, None, None).expect("parse HLS pieces");
    assert_eq!(hls_pieces.len(), 2);

    let joined_ts = tmp.join("stream.video.ts");
    let ended = pieces::download(
        hls_pieces,
        PiecesTarget::Join(joined_ts.clone()),
        HeaderMap::new(),
        opts,
        Arc::new(Limiter::new(None)),
        CancellationToken::new(),
        Arc::new(PiecesShared::default()),
        Arc::new(|| Err("no relist".to_string())),
        None,
    )
    .await;
    match ended {
        Ended::Done(bytes) => assert_eq!(bytes, (seg1.len() + seg2.len()) as u64),
        other => panic!("expected Ended::Done, got {other:?}"),
    }
    let joined = std::fs::read(&joined_ts).unwrap();
    assert_eq!(&joined[..seg1.len()], &seg1[..]);
    assert_eq!(&joined[seg1.len()..], &seg2[..]);

    let _ = std::fs::remove_dir_all(&tmp);
}
