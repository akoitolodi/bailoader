//! Fast pure-Rust HLS master & media playlist parser for Android's built-in video sniffer.
//!
//! Unlike `mdm_tools::manifest` (which strictly mirrors yt-dlp's single-origin parity rules),
//! this parser accepts cross-CDN variant playlists and single-variant media playlists so any
//! `.m3u8` captured by Android's WebView sniffer immediately populates the resolution picker.

use std::collections::HashMap;
use std::time::Duration;

use reqwest::header::HeaderMap;
use serde::Serialize;
use url::Url;

const MAX_PLAYLIST_BYTES: usize = 4 * 1024 * 1024;
const FETCH_TIMEOUT: Duration = Duration::from_secs(6);
const VARIANT_INSPECT_TIMEOUT: Duration = Duration::from_secs(3);

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct HlsVariant {
    pub id: String,
    pub label: String,
    pub url: String,
    pub audio_url: Option<String>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub fps: Option<f64>,
    pub bandwidth: Option<u64>,
    pub codecs: Option<String>,
    pub estimated_bytes: Option<u64>,
    pub is_audio_only: bool,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct HlsParseResult {
    pub ok: bool,
    pub title: String,
    pub duration_secs: Option<f64>,
    pub is_live: bool,
    pub is_drm: bool,
    pub variants: Vec<HlsVariant>,
    pub error: Option<String>,
}

impl HlsParseResult {
    pub fn err(msg: impl Into<String>) -> Self {
        Self {
            ok: false,
            title: String::new(),
            duration_secs: None,
            is_live: false,
            is_drm: false,
            variants: Vec::new(),
            error: Some(msg.into()),
        }
    }
}

pub async fn fetch_text(
    client: &reqwest::Client,
    url: &Url,
    headers: &HeaderMap,
) -> Result<(String, Url), String> {
    fetch_text_timeout(client, url, headers, FETCH_TIMEOUT).await
}

async fn fetch_text_timeout(
    client: &reqwest::Client,
    url: &Url,
    headers: &HeaderMap,
    timeout: Duration,
) -> Result<(String, Url), String> {
    let resp = tokio::time::timeout(
        timeout,
        client.get(url.clone()).headers(headers.clone()).send(),
    )
    .await
    .map_err(|_| "Timed out fetching HLS playlist".to_string())?
    .map_err(|e| format!("Network error fetching HLS playlist: {e}"))?;

    if !resp.status().is_success() {
        return Err(format!("Server returned HTTP {}", resp.status()));
    }
    let final_url = resp.url().clone();
    let bytes = tokio::time::timeout(timeout, resp.bytes())
        .await
        .map_err(|_| "Timed out reading HLS playlist body".to_string())?
        .map_err(|e| format!("Error reading HLS playlist body: {e}"))?;

    if bytes.len() > MAX_PLAYLIST_BYTES {
        return Err("HLS playlist exceeds 4 MB safety limit".to_string());
    }
    let text = String::from_utf8_lossy(&bytes).into_owned();
    Ok((text, final_url))
}

pub async fn probe_hls(
    url_str: &str,
    headers: &HeaderMap,
    opts: &mdm_engine::Options,
) -> HlsParseResult {
    let url = match Url::parse(url_str) {
        Ok(u) => u,
        Err(e) => return HlsParseResult::err(format!("Invalid URL: {e}")),
    };
    let client = match mdm_engine::http_client(opts, &url) {
        Ok(c) => c,
        Err(e) => return HlsParseResult::err(format!("HTTP client error: {e}")),
    };
    let (text, final_url) = match fetch_text(&client, &url, headers).await {
        Ok(v) => v,
        Err(e) => return HlsParseResult::err(e),
    };
    if !text.trim_start_matches('\u{feff}').starts_with("#EXTM3U") {
        return HlsParseResult::err("Not a valid #EXTM3U playlist");
    }

    let is_drm = has_drm(&text);
    let title = derive_title(&final_url);

    // Master playlist with variants
    if text.contains("#EXT-X-STREAM-INF:") {
        let mut parsed = parse_master(&text, &final_url, title, is_drm);
        if let Some(first_url) = parsed
            .variants
            .first()
            .and_then(|v| Url::parse(&v.url).ok())
            && let Ok((media_text, _)) =
                fetch_text_timeout(&client, &first_url, headers, VARIANT_INSPECT_TIMEOUT).await
        {
            let (dur, live, media_drm) = inspect_media_playlist(&media_text);
            parsed.duration_secs = dur;
            parsed.is_live = live;
            parsed.is_drm = parsed.is_drm || media_drm;
            if let Some(d) = dur {
                for v in &mut parsed.variants {
                    if let Some(bw) = v.bandwidth {
                        v.estimated_bytes = Some(((bw as f64) * d / 8.0) as u64);
                    }
                }
            }
        }
        return parsed;
    }

    // Single media playlist (directly contains segments)
    let (duration_secs, is_live, media_drm) = inspect_media_playlist(&text);
    HlsParseResult {
        ok: true,
        title,
        duration_secs,
        is_live,
        is_drm: is_drm || media_drm,
        variants: vec![HlsVariant {
            id: "default".to_string(),
            label: "Default HLS Stream".to_string(),
            url: final_url.to_string(),
            audio_url: None,
            width: None,
            height: None,
            fps: None,
            bandwidth: None,
            codecs: None,
            estimated_bytes: None,
            is_audio_only: false,
        }],
        error: None,
    }
}

fn parse_master(text: &str, base: &Url, title: String, is_drm: bool) -> HlsParseResult {
    let mut audio_groups: HashMap<String, String> = HashMap::new();
    let mut audio_variants: Vec<HlsVariant> = Vec::new();
    let mut video_variants: Vec<HlsVariant> = Vec::new();

    for line in text.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("#EXT-X-MEDIA:") {
            let attrs = parse_attrs(rest);
            if attrs.get("TYPE").map(String::as_str) == Some("AUDIO")
                && let (Some(group), Some(uri)) = (attrs.get("GROUP-ID"), attrs.get("URI"))
                && let Ok(resolved) = base.join(uri)
            {
                let is_default = attrs.get("DEFAULT").map(String::as_str) == Some("YES");
                if is_default || !audio_groups.contains_key(group) {
                    audio_groups.insert(group.clone(), resolved.to_string());
                }
                let name = attrs
                    .get("NAME")
                    .cloned()
                    .unwrap_or_else(|| "Audio".to_string());
                let lang = attrs
                    .get("LANGUAGE")
                    .map(|l| format!(" ({l})"))
                    .unwrap_or_default();
                audio_variants.push(HlsVariant {
                    id: format!("audio-{group}-{name}"),
                    label: format!("Audio Only · {name}{lang}"),
                    url: resolved.to_string(),
                    audio_url: None,
                    width: None,
                    height: None,
                    fps: None,
                    bandwidth: Some(128_000),
                    codecs: Some("AAC".to_string()),
                    estimated_bytes: None,
                    is_audio_only: true,
                });
            }
        }
    }

    let mut pending_attrs: Option<HashMap<String, String>> = None;
    let mut idx = 0usize;
    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("#EXT-X-STREAM-INF:") {
            pending_attrs = Some(parse_attrs(rest));
            continue;
        }
        if trimmed.starts_with('#') {
            continue;
        }
        if let Some(attrs) = pending_attrs.take() {
            let Ok(resolved) = base.join(trimmed) else {
                continue;
            };
            idx += 1;
            let bandwidth = attrs
                .get("AVERAGE-BANDWIDTH")
                .or_else(|| attrs.get("BANDWIDTH"))
                .and_then(|s| s.parse::<u64>().ok());
            let (width, height) = attrs
                .get("RESOLUTION")
                .and_then(|r| r.split_once('x').or_else(|| r.split_once('X')))
                .map(|(w, h)| (w.parse::<u32>().ok(), h.parse::<u32>().ok()))
                .unwrap_or((None, None));
            let fps = attrs
                .get("FRAME-RATE")
                .and_then(|f| f.parse::<f64>().ok());
            let codecs = attrs.get("CODECS").cloned();
            let audio_url = attrs
                .get("AUDIO")
                .and_then(|g| audio_groups.get(g))
                .cloned();
            let codec_tag = codecs.as_deref().and_then(friendly_video_codec);

            let mut parts = Vec::new();
            if let Some(h) = height {
                parts.push(format!("{h}p"));
            } else if let Some(bw) = bandwidth {
                parts.push(format!("{} kbps", bw / 1000));
            } else {
                parts.push(format!("Stream {idx}"));
            }
            if let Some(f) = fps
                && f >= 48.0
            {
                parts.push(format!("{} fps", f.round() as u32));
            }
            if let Some(c) = codec_tag {
                parts.push(c.to_string());
            } else if let Some(bw) = bandwidth
                && height.is_some()
            {
                parts.push(format!("{} kbps", bw / 1000));
            }

            video_variants.push(HlsVariant {
                id: format!("hls-{idx}"),
                label: parts.join(" · "),
                url: resolved.to_string(),
                audio_url,
                width,
                height,
                fps,
                bandwidth,
                codecs,
                estimated_bytes: None,
                is_audio_only: false,
            });
        }
    }

    // Best quality first (highest height, then highest bandwidth).
    video_variants.sort_by(|a, b| {
        b.height
            .unwrap_or(0)
            .cmp(&a.height.unwrap_or(0))
            .then_with(|| b.bandwidth.unwrap_or(0).cmp(&a.bandwidth.unwrap_or(0)))
    });

    // Deduplicate identical URLs.
    let mut seen = std::collections::HashSet::new();
    let mut variants: Vec<HlsVariant> = video_variants
        .into_iter()
        .chain(audio_variants)
        .filter(|v| seen.insert(v.url.clone()))
        .collect();

    if variants.is_empty() {
        variants.push(HlsVariant {
            id: "default".to_string(),
            label: "Default HLS Stream".to_string(),
            url: base.to_string(),
            audio_url: None,
            width: None,
            height: None,
            fps: None,
            bandwidth: None,
            codecs: None,
            estimated_bytes: None,
            is_audio_only: false,
        });
    }

    HlsParseResult {
        ok: true,
        title,
        duration_secs: None,
        is_live: false,
        is_drm,
        variants,
        error: None,
    }
}

fn inspect_media_playlist(text: &str) -> (Option<f64>, bool, bool) {
    let mut sum = 0.0f64;
    let mut count = 0usize;
    let is_endlist = text.contains("#EXT-X-ENDLIST");
    for line in text.lines() {
        if let Some(rest) = line.trim().strip_prefix("#EXTINF:")
            && let Some(num) = rest.split(',').next()
            && let Ok(secs) = num.trim().parse::<f64>()
            && secs.is_finite()
            && secs >= 0.0
        {
            sum += secs;
            count += 1;
        }
    }
    let duration = if count > 0 && sum > 0.0 {
        Some(sum)
    } else {
        None
    };
    let is_live = count > 0 && !is_endlist;
    (duration, is_live, has_drm(text))
}

fn has_drm(text: &str) -> bool {
    text.lines().any(|l| {
        let t = l.trim();
        (t.starts_with("#EXT-X-KEY:") || t.starts_with("#EXT-X-SESSION-KEY:"))
            && (t.contains("METHOD=SAMPLE-AES")
                || t.contains("com.widevine")
                || t.contains("com.apple.streamingkeydelivery")
                || t.contains("com.microsoft.playready"))
    })
}

fn derive_title(url: &Url) -> String {
    url.path_segments()
        .and_then(|mut s| s.next_back())
        .map(|seg| seg.trim_end_matches(".m3u8").trim_end_matches(".m3u"))
        .filter(|s| !s.is_empty() && *s != "master" && *s != "index" && *s != "playlist")
        .unwrap_or("video")
        .to_string()
}

fn friendly_video_codec(codecs: &str) -> Option<&'static str> {
    let lower = codecs.to_ascii_lowercase();
    if lower.contains("av01") {
        Some("AV1")
    } else if lower.contains("hvc1") || lower.contains("hev1") {
        Some("HEVC")
    } else if lower.contains("vp09") || lower.contains("vp9") {
        Some("VP9")
    } else if lower.contains("avc1") || lower.contains("avc3") {
        Some("H.264")
    } else {
        None
    }
}

fn parse_attrs(input: &str) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let bytes = input.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        while i < bytes.len() && (bytes[i] == b' ' || bytes[i] == b',') {
            i += 1;
        }
        let key_start = i;
        while i < bytes.len() && bytes[i] != b'=' && bytes[i] != b',' {
            i += 1;
        }
        if i >= bytes.len() || bytes[i] != b'=' {
            break;
        }
        let key = input[key_start..i].trim().to_ascii_uppercase();
        i += 1; // skip '='
        let val = if i < bytes.len() && bytes[i] == b'"' {
            i += 1;
            let start = i;
            while i < bytes.len() && bytes[i] != b'"' {
                i += 1;
            }
            let s = input[start..i].to_string();
            if i < bytes.len() && bytes[i] == b'"' {
                i += 1;
            }
            s
        } else {
            let start = i;
            while i < bytes.len() && bytes[i] != b',' {
                i += 1;
            }
            input[start..i].trim().to_string()
        };
        if !key.is_empty() {
            map.insert(key, val);
        }
    }
    map
}


/// Returns true if the HLS media playlist uses fMP4 init segments (`#EXT-X-MAP`) or
/// stream discontinuities (`#EXT-X-DISCONTINUITY`), where raw byte-concatenation breaks
/// timestamps/atoms and FFmpeg should read a local `.m3u8` referencing the downloaded pieces.
pub fn needs_local_playlist(text: &str) -> bool {
    text.lines().any(|l| {
        let t = l.trim();
        t.starts_with("#EXT-X-MAP:") || t.starts_with("#EXT-X-DISCONTINUITY")
    })
}

/// Rewrites an HLS media playlist to reference already-downloaded, already-decrypted local
/// piece files (`000000`, `000001`, ...) in exact index parity with `mdm_tools::pieces::hls()`.
pub fn build_local_playlist(text: &str) -> String {
    let mut out = String::from("#EXTM3U\n");
    let mut idx = 0usize;
    let mut saw_endlist = false;

    for raw in text.lines() {
        let line = raw.trim();
        if line.is_empty() || line == "#EXTM3U" {
            continue;
        }
        if !line.starts_with('#') {
            out.push_str(&format!("{idx:06}\n"));
            idx += 1;
        } else if line.starts_with("#EXT-X-MAP:") {
            out.push_str(&format!("#EXT-X-MAP:URI=\"{idx:06}\"\n"));
            idx += 1;
        } else if line.starts_with("#EXT-X-KEY:") || line.starts_with("#EXT-X-BYTERANGE:") {
            // Pieces are already decrypted and byte-range sliced on disk.
            continue;
        } else if line.starts_with("#EXT-X-ENDLIST") {
            saw_endlist = true;
            out.push_str("#EXT-X-ENDLIST\n");
        } else if line.starts_with("#EXT-X-VERSION:")
            || line.starts_with("#EXT-X-TARGETDURATION:")
            || line.starts_with("#EXT-X-MEDIA-SEQUENCE:")
            || line.starts_with("#EXT-X-PLAYLIST-TYPE:")
            || line.starts_with("#EXT-X-INDEPENDENT-SEGMENTS")
            || line.starts_with("#EXT-X-DISCONTINUITY")
            || line.starts_with("#EXTINF:")
        {
            out.push_str(line);
            out.push('\n');
        }
    }
    if !saw_endlist {
        out.push_str("#EXT-X-ENDLIST\n");
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_cross_cdn_master_with_audio_groups_and_sorts_best_first() {
        let playlist = r#"#EXTM3U
#EXT-X-VERSION:4
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="https://audio-cdn.example.net/en/audio.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=854x480,FRAME-RATE=30.0,CODECS="avc1.64001f,mp4a.40.2",AUDIO="aac"
480p/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=6200000,RESOLUTION=1920x1080,FRAME-RATE=60.0,CODECS="avc1.64002a,mp4a.40.2",AUDIO="aac"
https://video-cdn.example.net/1080p/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=3200000,RESOLUTION=1280x720,CODECS="av01.0.08M.08",AUDIO="aac"
720p/index.m3u8
"#;
        let base = Url::parse("https://origin.example.com/watch/my_clip.m3u8").unwrap();
        let parsed = parse_master(playlist, &base, derive_title(&base), false);
        assert!(parsed.ok);
        assert_eq!(parsed.title, "my_clip");
        assert!(!parsed.is_drm);
        assert_eq!(parsed.variants.len(), 4);
        assert_eq!(parsed.variants[0].height, Some(1080));
        assert_eq!(parsed.variants[0].label, "1080p · 60 fps · H.264");
        assert_eq!(
            parsed.variants[0].audio_url.as_deref(),
            Some("https://audio-cdn.example.net/en/audio.m3u8")
        );
        assert_eq!(parsed.variants[1].height, Some(720));
        assert!(parsed.variants[1].label.contains("AV1"));
        assert_eq!(parsed.variants[2].height, Some(480));
        assert_eq!(
            parsed.variants[2].url,
            "https://origin.example.com/watch/480p/index.m3u8"
        );
        assert!(parsed.variants[3].is_audio_only);
    }

    #[test]
    fn detects_vod_duration_live_and_drm() {
        let vod = "#EXTM3U\n#EXTINF:6.0,\nseg1.ts\n#EXTINF:4.5,\nseg2.ts\n#EXT-X-ENDLIST\n";
        let (dur, live, drm) = inspect_media_playlist(vod);
        assert_eq!(dur, Some(10.5));
        assert!(!live);
        assert!(!drm);

        let live_drm = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://widevine\"\n#EXTINF:4.0,\nseg1.ts\n";
        let (dur2, live2, drm2) = inspect_media_playlist(live_drm);
        assert_eq!(dur2, Some(4.0));
        assert!(live2);
        assert!(drm2);
    }

    #[test]
    fn rewrites_fmp4_discontinuity_playlist_to_local_piece_indices() {
        let playlist = "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n            #EXT-X-MAP:URI=\"init1.mp4\"\n            #EXT-X-KEY:METHOD=AES-128,URI=\"k.key\"\n            #EXTINF:4.0,\nseg1.m4s\n            #EXT-X-DISCONTINUITY\n            #EXT-X-MAP:URI=\"init2.mp4\"\n            #EXTINF:5.0,\nseg2.m4s\n            #EXT-X-ENDLIST\n";
        assert!(needs_local_playlist(playlist));
        let local = build_local_playlist(playlist);
        assert!(local.contains("#EXT-X-MAP:URI=\"000000\""));
        assert!(local.contains("000001\n"));
        assert!(local.contains("#EXT-X-DISCONTINUITY\n"));
        assert!(local.contains("#EXT-X-MAP:URI=\"000002\""));
        assert!(local.contains("000003\n"));
        assert!(!local.contains("#EXT-X-KEY:"));
    }
}
