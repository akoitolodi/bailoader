//! JNI bridge exposing Mister Download Manager's Rust engine (`mdm-engine`) and
//! multi-connection HLS segment engine (`mdm-tools::pieces`) to the Android Kotlin app.

mod hls;

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use jni::JNIEnv;
use jni::objects::{JClass, JString};
use jni::sys::{jint, jlong, jstring};
use mdm_engine::download::{ConnStatus, Destination, Download, Options, Request, State};
use mdm_engine::limiter::Limiter;
use mdm_engine::state::state_path;
use mdm_tools::pieces::{self, Ended, Shared as PiecesShared, Target as PiecesTarget};
use reqwest::header::{HeaderMap, HeaderName, HeaderValue};
use serde::Serialize;
use tokio::runtime::Runtime;
use tokio_util::sync::CancellationToken;
use url::Url;

static RUNTIME: OnceLock<Runtime> = OnceLock::new();
static GLOBAL_LIMITER: OnceLock<Arc<Limiter>> = OnceLock::new();
static MANAGER: OnceLock<Mutex<HashMap<String, TaskEntry>>> = OnceLock::new();

fn runtime() -> &'static Runtime {
    RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(8)
            .thread_name("mdm-engine")
            .build()
            .expect("tokio runtime")
    })
}

fn global_limiter() -> Arc<Limiter> {
    GLOBAL_LIMITER.get_or_init(|| Arc::new(Limiter::new(None))).clone()
}

fn manager() -> &'static Mutex<HashMap<String, TaskEntry>> {
    MANAGER.get_or_init(|| Mutex::new(HashMap::new()))
}

enum TaskKind {
    Direct {
        download: Download,
        dest_hint: PathBuf,
    },
    Hls {
        shared: Arc<PiecesShared>,
        audio_shared: Arc<PiecesShared>,
        cancel: CancellationToken,
        limiter: Arc<Limiter>,
        status: Arc<Mutex<HlsTaskStatus>>,
        url: String,
    },
}

struct TaskEntry {
    kind: TaskKind,
    last_bytes: u64,
    last_tick: Instant,
    smoothed_speed: u64,
}

#[derive(Clone, Debug)]
struct HlsTaskStatus {
    state: String,
    file: Option<PathBuf>,
    audio_file: Option<PathBuf>,
    total_pieces: usize,
    estimated_total: Option<u64>,
    error: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SegmentDto {
    start: u64,
    cursor: u64,
    end: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SnapshotDto {
    id: String,
    state: String,
    url: String,
    file: Option<String>,
    audio_file: Option<String>,
    state_file: Option<String>,
    size: Option<u64>,
    downloaded: u64,
    speed_bytes_per_sec: u64,
    active_connections: usize,
    resumable: Option<bool>,
    segments: Vec<SegmentDto>,
    error: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProbeDto {
    ok: bool,
    final_url: Option<String>,
    file_name: Option<String>,
    size: Option<u64>,
    web_page: bool,
    error: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ActionResult {
    ok: bool,
    error: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PageVideoDto {
    url: String,
    title: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PageVideosResult {
    ok: bool,
    videos: Vec<PageVideoDto>,
    error: Option<String>,
}

fn jstr(env: &mut JNIEnv, s: JString) -> String {
    env.get_string(&s)
        .map(|js| js.into())
        .unwrap_or_default()
}

fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn parse_headers(json: &str) -> HeaderMap {
    let mut map = HeaderMap::new();
    let Ok(parsed) = serde_json::from_str::<HashMap<String, String>>(json) else {
        return map;
    };
    for (k, v) in parsed {
        if let (Ok(name), Ok(val)) = (
            HeaderName::from_bytes(k.trim().as_bytes()),
            HeaderValue::from_str(v.trim()),
        ) {
            map.insert(name, val);
        }
    }
    map
}

fn default_options(max_connections: u32, speed_limit: Option<u64>, headers: &HeaderMap) -> Options {
    let mut opts = Options {
        max_connections: max_connections.clamp(1, 32),
        connect_timeout: Duration::from_secs(10),
        read_timeout: Duration::from_secs(12),
        max_retries: 15,
        retry_delay: Duration::from_millis(500),
        shed_slow: true,
        speed_limit: speed_limit.filter(|&r| r > 0),
        global: Some(global_limiter()),
        save_interval: Duration::from_secs(2),
        ..Options::default()
    };
    if let Some(ua) = headers
        .get(reqwest::header::USER_AGENT)
        .and_then(|v| v.to_str().ok())
        .filter(|s| !s.is_empty())
    {
        opts.speak_as(ua.to_string());
    }
    opts
}

fn probe_options(headers: &HeaderMap) -> Options {
    let mut opts = default_options(4, None, headers);
    opts.connect_timeout = Duration::from_secs(6);
    opts.read_timeout = Duration::from_secs(6);
    opts.max_retries = 1;
    opts.retry_delay = Duration::from_millis(300);
    opts
}

fn apply_host_tuning(opts: &mut Options, url: &Url) {
    if let Some(host) = url.host_str() {
        let lower = host.to_ascii_lowercase();
        if lower.contains("googlevideo.com") {
            // Bypass YouTube single-stream bandwidth throttling using 10 MB range chunks
            opts.request_cap = Some(10 * 1024 * 1024);
        }
    }
}

fn state_name(s: State) -> &'static str {
    match s {
        State::Probing => "probing",
        State::Downloading => "downloading",
        State::Verifying => "verifying",
        State::Merging => "merging",
        State::Completing => "completing",
        State::Stopping => "stopping",
        State::Done => "done",
        State::Failed => "failed",
        State::Cancelled => "paused",
    }
}

fn make_dest(dest_dir: &str, file_name: &str) -> (Destination, PathBuf) {
    let dir = PathBuf::from(dest_dir);
    let _ = std::fs::create_dir_all(&dir);
    let trimmed = file_name.trim();
    if trimmed.is_empty() {
        (Destination::Dir(dir.clone()), dir)
    } else {
        let safe = mdm_engine::naming::sanitize(trimmed);
        let full = dir.join(safe);
        (Destination::Free(full.clone()), full)
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_initEngine(
    mut env: JNIEnv,
    _class: JClass,
    _state_dir: JString,
) -> jstring {
    let _ = runtime();
    let _ = global_limiter();
    let _ = manager();
    let out = serde_json::to_string(&ActionResult {
        ok: true,
        error: None,
    })
    .unwrap_or_default();
    to_jstring(&mut env, &out)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_setGlobalSpeedLimit(
    _env: JNIEnv,
    _class: JClass,
    bytes_per_sec: jlong,
) {
    let limit = if bytes_per_sec > 0 {
        Some(bytes_per_sec as u64)
    } else {
        None
    };
    global_limiter().set(limit);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_probeUrl(
    mut env: JNIEnv,
    _class: JClass,
    url_str: JString,
    headers_json: JString,
) -> jstring {
    let raw_url = jstr(&mut env, url_str);
    let headers = parse_headers(&jstr(&mut env, headers_json));
    let opts = probe_options(&headers);

    let dto = match Url::parse(raw_url.trim()) {
        Err(e) => ProbeDto {
            ok: false,
            final_url: None,
            file_name: None,
            size: None,
            web_page: false,
            error: Some(format!("Invalid URL: {e}")),
        },
        Ok(url) => match runtime().block_on(mdm_engine::probe(url, headers, &opts)) {
            Ok(info) => ProbeDto {
                ok: true,
                final_url: Some(info.final_url.to_string()),
                file_name: Some(info.file_name),
                size: info.size,
                web_page: info.web_page,
                error: None,
            },
            Err(e) => ProbeDto {
                ok: false,
                final_url: None,
                file_name: None,
                size: None,
                web_page: false,
                error: Some(e.to_string()),
            },
        },
    };

    let json = serde_json::to_string(&dto).unwrap_or_default();
    to_jstring(&mut env, &json)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_parseHlsMaster(
    mut env: JNIEnv,
    _class: JClass,
    url_str: JString,
    headers_json: JString,
) -> jstring {
    let raw_url = jstr(&mut env, url_str);
    let headers = parse_headers(&jstr(&mut env, headers_json));
    let opts = probe_options(&headers);
    let result = runtime().block_on(hls::probe_hls(raw_url.trim(), &headers, &opts));
    let json = serde_json::to_string(&result).unwrap_or_default();
    to_jstring(&mut env, &json)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_extractPageVideos(
    mut env: JNIEnv,
    _class: JClass,
    url_str: JString,
    headers_json: JString,
) -> jstring {
    let raw_url = jstr(&mut env, url_str);
    let headers = parse_headers(&jstr(&mut env, headers_json));
    let opts = probe_options(&headers);

    let result = match Url::parse(raw_url.trim()) {
        Err(e) => PageVideosResult {
            ok: false,
            videos: Vec::new(),
            error: Some(format!("Invalid URL: {e}")),
        },
        Ok(url) => match runtime().block_on(mdm_engine::page_videos(url, headers, &opts)) {
            Ok((_final_url, declared)) => {
                let mut videos = Vec::new();
                let mut seen = std::collections::HashSet::new();
                for v in declared
                    .main()
                    .into_iter()
                    .chain(declared.json_ld.iter())
                    .chain(declared.open_graph.iter())
                    .chain(declared.twitter.iter())
                {
                    let u = v.address.to_string();
                    if seen.insert(u.clone()) {
                        videos.push(PageVideoDto {
                            url: u,
                            title: v.name.clone(),
                        });
                    }
                }
                PageVideosResult {
                    ok: true,
                    videos,
                    error: None,
                }
            }
            Err(e) => PageVideosResult {
                ok: false,
                videos: Vec::new(),
                error: Some(e.to_string()),
            },
        },
    };
    let json = serde_json::to_string(&result).unwrap_or_default();
    to_jstring(&mut env, &json)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_startDownload(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    url_str: JString,
    dest_dir: JString,
    file_name: JString,
    headers_json: JString,
    max_connections: jint,
    speed_limit: jlong,
) -> jstring {
    let task_id = jstr(&mut env, id);
    let raw_url = jstr(&mut env, url_str);
    let dest_dir_s = jstr(&mut env, dest_dir);
    let file_name_s = jstr(&mut env, file_name);
    let headers = parse_headers(&jstr(&mut env, headers_json));
    let conns = (max_connections.max(1)) as u32;
    let limit = (speed_limit > 0).then_some(speed_limit as u64);

    let res = match Url::parse(raw_url.trim()) {
        Err(e) => ActionResult {
            ok: false,
            error: Some(format!("Invalid URL: {e}")),
        },
        Ok(url) => {
            let (dest, hint) = make_dest(&dest_dir_s, &file_name_s);
            let mut opts = default_options(conns, limit, &headers);
            apply_host_tuning(&mut opts, &url);
            let req = Request { url, headers, dest };
            let st_file = state_path(&hint);
            let _guard = runtime().enter();
            let dl = if file_name_s.trim().is_empty() {
                Download::start(req, opts)
            } else {
                Download::start_or_resume_own(st_file, req, opts, None)
            };
            let mut map = manager().lock().unwrap();
            map.insert(
                task_id,
                TaskEntry {
                    kind: TaskKind::Direct {
                        download: dl,
                        dest_hint: hint,
                    },
                    last_bytes: 0,
                    last_tick: Instant::now(),
                    smoothed_speed: 0,
                },
            );
            ActionResult {
                ok: true,
                error: None,
            }
        }
    };
    let json = serde_json::to_string(&res).unwrap_or_default();
    to_jstring(&mut env, &json)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_resumeDownload(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    state_file_str: JString,
    url_str: JString,
    dest_dir: JString,
    file_name: JString,
    headers_json: JString,
    max_connections: jint,
    speed_limit: jlong,
) -> jstring {
    let task_id = jstr(&mut env, id);
    let state_file_s = jstr(&mut env, state_file_str);
    let raw_url = jstr(&mut env, url_str);
    let dest_dir_s = jstr(&mut env, dest_dir);
    let file_name_s = jstr(&mut env, file_name);
    let headers = parse_headers(&jstr(&mut env, headers_json));
    let conns = (max_connections.max(1)) as u32;
    let limit = (speed_limit > 0).then_some(speed_limit as u64);

    let res = match Url::parse(raw_url.trim()) {
        Err(e) => ActionResult {
            ok: false,
            error: Some(format!("Invalid URL: {e}")),
        },
        Ok(url) => {
            let (dest, hint) = make_dest(&dest_dir_s, &file_name_s);
            let st_path = if state_file_s.trim().is_empty() {
                state_path(&hint)
            } else {
                PathBuf::from(state_file_s.trim())
            };
            let mut opts = default_options(conns, limit, &headers);
            apply_host_tuning(&mut opts, &url);
            let req = Request { url, headers, dest };
            let _guard = runtime().enter();
            let dl = Download::resume_or_start(st_path, req, opts, None, 0);
            let mut map = manager().lock().unwrap();
            map.insert(
                task_id,
                TaskEntry {
                    kind: TaskKind::Direct {
                        download: dl,
                        dest_hint: hint,
                    },
                    last_bytes: 0,
                    last_tick: Instant::now(),
                    smoothed_speed: 0,
                },
            );
            ActionResult {
                ok: true,
                error: None,
            }
        }
    };
    let json = serde_json::to_string(&res).unwrap_or_default();
    to_jstring(&mut env, &json)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_startHlsDownload(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    video_playlist_url: JString,
    audio_playlist_url: JString,
    dest_dir: JString,
    file_name: JString,
    headers_json: JString,
    max_connections: jint,
    estimated_bytes: jlong,
) -> jstring {
    let task_id = jstr(&mut env, id);
    let video_url_s = jstr(&mut env, video_playlist_url);
    let audio_url_s = jstr(&mut env, audio_playlist_url);
    let dest_dir_s = jstr(&mut env, dest_dir);
    let file_name_s = jstr(&mut env, file_name);
    let headers = parse_headers(&jstr(&mut env, headers_json));
    let conns = (max_connections.max(1)) as u32;
    let est = (estimated_bytes > 0).then_some(estimated_bytes as u64);

    let video_url = match Url::parse(video_url_s.trim()) {
        Ok(u) => u,
        Err(e) => {
            let out = serde_json::to_string(&ActionResult {
                ok: false,
                error: Some(format!("Invalid HLS URL: {e}")),
            })
            .unwrap_or_default();
            return to_jstring(&mut env, &out);
        }
    };

    let dir = PathBuf::from(&dest_dir_s);
    let _ = std::fs::create_dir_all(&dir);
    let safe_stem = mdm_engine::naming::sanitize(
        file_name_s
            .trim()
            .trim_end_matches(".mp4")
            .trim_end_matches(".ts"),
    );
    let video_out = dir.join(format!("{safe_stem}.video.ts"));
    let audio_out = if !audio_url_s.trim().is_empty() {
        Some(dir.join(format!("{safe_stem}.audio.ts")))
    } else {
        None
    };

    let shared = Arc::new(PiecesShared::default());
    let audio_shared = Arc::new(PiecesShared::default());
    let cancel = CancellationToken::new();
    let limiter = Arc::new(Limiter::new(None));
    let status = Arc::new(Mutex::new(HlsTaskStatus {
        state: "probing".to_string(),
        file: Some(video_out.clone()),
        audio_file: audio_out.clone(),
        total_pieces: 0,
        estimated_total: est,
        error: None,
    }));

    {
        let mut map = manager().lock().unwrap();
        map.insert(
            task_id.clone(),
            TaskEntry {
                kind: TaskKind::Hls {
                    shared: shared.clone(),
                    audio_shared: audio_shared.clone(),
                    cancel: cancel.clone(),
                    limiter: limiter.clone(),
                    status: status.clone(),
                    url: video_url_s.clone(),
                },
                last_bytes: 0,
                last_tick: Instant::now(),
                smoothed_speed: 0,
            },
        );
    }

    let opts = default_options(conns, None, &headers);
    runtime().spawn(async move {
        let client = match mdm_engine::http_client(&opts, &video_url) {
            Ok(c) => c,
            Err(e) => {
                let mut st = status.lock().unwrap();
                st.state = "failed".to_string();
                st.error = Some(e.to_string());
                return;
            }
        };

        let (v_text, v_final) = match hls::fetch_text(&client, &video_url, &headers).await {
            Ok(v) => v,
            Err(e) => {
                let mut st = status.lock().unwrap();
                st.state = "failed".to_string();
                st.error = Some(e);
                return;
            }
        };

        let v_pieces = match pieces::hls(&v_text, &v_final, None, None) {
            Ok(p) if !p.is_empty() => p,
            Ok(_) => {
                let mut st = status.lock().unwrap();
                st.state = "failed".to_string();
                st.error = Some("HLS playlist had no media segments".to_string());
                return;
            }
            Err(unlisted) => {
                let mut st = status.lock().unwrap();
                st.state = "failed".to_string();
                st.error = Some(format!("Unsupported HLS playlist: {unlisted:?}"));
                return;
            }
        };

        {
            let mut st = status.lock().unwrap();
            st.state = "downloading".to_string();
            st.total_pieces = v_pieces.len();
        }

        let no_relist: pieces::Relist =
            Arc::new(|| Err("Playlist expired; please refresh stream".to_string()));

        let v_use_local_m3u8 = hls::needs_local_playlist(&v_text);
        let v_pieces_dir = dir.join(format!("{safe_stem}.video.hls"));
        let v_target = if v_use_local_m3u8 {
            PiecesTarget::Dir(v_pieces_dir.clone())
        } else {
            PiecesTarget::Join(video_out.clone())
        };

        let v_ended = pieces::download(
            v_pieces,
            v_target,
            headers.clone(),
            opts.clone(),
            limiter.clone(),
            cancel.clone(),
            shared.clone(),
            no_relist.clone(),
            None,
        )
        .await;

        match v_ended {
            Ended::Stopped => {
                status.lock().unwrap().state = "paused".to_string();
                return;
            }
            Ended::Failed(msg) => {
                let mut st = status.lock().unwrap();
                st.state = "failed".to_string();
                st.error = Some(msg);
                return;
            }
            Ended::Done(_) => {
                if v_use_local_m3u8 {
                    let local_m3u8 = v_pieces_dir.join("playlist.m3u8");
                    if let Err(e) = std::fs::write(&local_m3u8, hls::build_local_playlist(&v_text)) {
                        let mut st = status.lock().unwrap();
                        st.state = "failed".to_string();
                        st.error = Some(format!("Failed writing local HLS playlist: {e}"));
                        return;
                    }
                    status.lock().unwrap().file = Some(local_m3u8);
                }
            }
        }

        // Optional separate audio rendition playlist
        if let (Some(audio_path), Ok(audio_url)) = (audio_out, Url::parse(audio_url_s.trim())) {
            let (a_text, a_final) = match hls::fetch_text(&client, &audio_url, &headers).await {
                Ok(v) => v,
                Err(e) => {
                    let mut st = status.lock().unwrap();
                    st.state = "failed".to_string();
                    st.error = Some(format!("Audio playlist fetch failed: {e}"));
                    return;
                }
            };
            if let Ok(a_pieces) = pieces::hls(&a_text, &a_final, None, None)
                && !a_pieces.is_empty()
            {
                let a_use_local_m3u8 = hls::needs_local_playlist(&a_text);
                let a_pieces_dir = dir.join(format!("{safe_stem}.audio.hls"));
                let a_target = if a_use_local_m3u8 {
                    PiecesTarget::Dir(a_pieces_dir.clone())
                } else {
                    PiecesTarget::Join(audio_path)
                };
                let a_ended = pieces::download(
                    a_pieces,
                    a_target,
                    headers,
                    opts,
                    limiter,
                    cancel,
                    audio_shared,
                    no_relist,
                    None,
                )
                .await;
                match a_ended {
                    Ended::Stopped => {
                        status.lock().unwrap().state = "paused".to_string();
                        return;
                    }
                    Ended::Failed(msg) => {
                        let mut st = status.lock().unwrap();
                        st.state = "failed".to_string();
                        st.error = Some(msg);
                        return;
                    }
                    Ended::Done(_) => {
                        if a_use_local_m3u8 {
                            let local_a_m3u8 = a_pieces_dir.join("playlist.m3u8");
                            if let Err(e) =
                                std::fs::write(&local_a_m3u8, hls::build_local_playlist(&a_text))
                            {
                                let mut st = status.lock().unwrap();
                                st.state = "failed".to_string();
                                st.error = Some(format!("Failed writing audio HLS playlist: {e}"));
                                return;
                            }
                            status.lock().unwrap().audio_file = Some(local_a_m3u8);
                        }
                    }
                }
            }
        }

        status.lock().unwrap().state = "done".to_string();
    });

    let out = serde_json::to_string(&ActionResult {
        ok: true,
        error: None,
    })
    .unwrap_or_default();
    to_jstring(&mut env, &out)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_pauseDownload(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) {
    let task_id = jstr(&mut env, id);
    let map = manager().lock().unwrap();
    if let Some(entry) = map.get(&task_id) {
        match &entry.kind {
            TaskKind::Direct { download, .. } => download.cancel(),
            TaskKind::Hls { cancel, .. } => cancel.cancel(),
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_removeDownload(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) {
    let task_id = jstr(&mut env, id);
    let mut map = manager().lock().unwrap();
    if let Some(entry) = map.remove(&task_id) {
        match &entry.kind {
            TaskKind::Direct { download, .. } => download.cancel(),
            TaskKind::Hls { cancel, .. } => cancel.cancel(),
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_setTaskSpeedLimit(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    bytes_per_sec: jlong,
) {
    let task_id = jstr(&mut env, id);
    let limit = (bytes_per_sec > 0).then_some(bytes_per_sec as u64);
    let map = manager().lock().unwrap();
    if let Some(entry) = map.get(&task_id) {
        match &entry.kind {
            TaskKind::Direct { download, .. } => download.set_speed_limit(limit),
            TaskKind::Hls { limiter, .. } => limiter.set(limit),
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_mdm_android_engine_NativeEngine_getSnapshotsJson(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let now = Instant::now();
    let mut out = Vec::new();
    let mut map = manager().lock().unwrap();
    for (id, entry) in map.iter_mut() {
        let dto = match &entry.kind {
            TaskKind::Direct {
                download,
                dest_hint,
            } => {
                let snap = download.snapshot();
                let active_conns = snap
                    .connections
                    .iter()
                    .filter(|c| {
                        matches!(
                            c.status,
                            ConnStatus::Connecting | ConnStatus::Receiving | ConnStatus::Retrying(_)
                        )
                    })
                    .count();
                let reported_speed: u64 = snap.connections.iter().map(|c| c.speed).sum();
                let elapsed = now.duration_since(entry.last_tick).as_secs_f64();
                let speed = if reported_speed > 0 {
                    entry.smoothed_speed = reported_speed;
                    reported_speed
                } else if elapsed >= 0.25 {
                    let delta = snap.downloaded.saturating_sub(entry.last_bytes);
                    let inst = (delta as f64 / elapsed) as u64;
                    entry.smoothed_speed = inst;
                    entry.last_bytes = snap.downloaded;
                    entry.last_tick = now;
                    inst
                } else {
                    entry.smoothed_speed
                };
                if reported_speed > 0 && elapsed >= 0.25 {
                    entry.last_bytes = snap.downloaded;
                    entry.last_tick = now;
                }
                let final_file = snap.file.as_deref().unwrap_or(dest_hint.as_path());
                let st_path = state_path(final_file);
                SnapshotDto {
                    id: id.clone(),
                    state: state_name(snap.state).to_string(),
                    url: snap.url.to_string(),
                    file: snap
                        .file
                        .as_ref()
                        .map(|p| p.to_string_lossy().into_owned()),
                    audio_file: None,
                    state_file: Some(st_path.to_string_lossy().into_owned()),
                    size: snap.size,
                    downloaded: snap.downloaded,
                    speed_bytes_per_sec: if snap.state == State::Downloading {
                        speed
                    } else {
                        0
                    },
                    active_connections: active_conns,
                    resumable: snap.resumable,
                    segments: snap
                        .segments
                        .iter()
                        .map(|s| SegmentDto {
                            start: s.start,
                            cursor: s.cursor,
                            end: s.end,
                        })
                        .collect(),
                    error: snap.error,
                }
            }
            TaskKind::Hls {
                shared,
                audio_shared,
                status,
                url,
                ..
            } => {
                let st = status.lock().unwrap().clone();
                let video_dl = shared.downloaded();
                let audio_dl = audio_shared.downloaded();
                let downloaded = video_dl.saturating_add(audio_dl);
                let base_total = shared.total(st.total_pieces, st.estimated_total);
                let total = base_total.map(|t| t.max(downloaded));
                let segs = total
                    .map(|t| shared.segments(t))
                    .unwrap_or_default()
                    .into_iter()
                    .map(|s| SegmentDto {
                        start: s.start,
                        cursor: s.cursor,
                        end: s.end,
                    })
                    .collect();
                let active_conns = shared
                    .connections()
                    .iter()
                    .chain(audio_shared.connections().iter())
                    .filter(|c| matches!(c.status, ConnStatus::Connecting | ConnStatus::Receiving))
                    .count();
                let elapsed = now.duration_since(entry.last_tick).as_secs_f64();
                let speed = if elapsed >= 0.35 {
                    let delta = downloaded.saturating_sub(entry.last_bytes);
                    let inst = (delta as f64 / elapsed) as u64;
                    let smoothed = if entry.smoothed_speed > 0 && inst == 0 && elapsed < 2.0 {
                        entry.smoothed_speed / 2
                    } else if entry.smoothed_speed > 0 {
                        (entry.smoothed_speed * 3 + inst * 7) / 10
                    } else {
                        inst
                    };
                    entry.smoothed_speed = smoothed;
                    entry.last_bytes = downloaded;
                    entry.last_tick = now;
                    smoothed
                } else {
                    entry.smoothed_speed
                };
                SnapshotDto {
                    id: id.clone(),
                    state: st.state.clone(),
                    url: url.clone(),
                    file: st.file.as_ref().map(|p| path_to_string(p)),
                    audio_file: st.audio_file.as_ref().map(|p| path_to_string(p)),
                    state_file: None,
                    size: total,
                    downloaded,
                    speed_bytes_per_sec: if st.state == "downloading" { speed } else { 0 },
                    active_connections: active_conns,
                    resumable: Some(true),
                    segments: segs,
                    error: st.error,
                }
            }
        };
        out.push(dto);
    }
    let json = serde_json::to_string(&out).unwrap_or_else(|_| "[]".to_string());
    to_jstring(&mut env, &json)
}

fn path_to_string(p: &Path) -> String {
    p.to_string_lossy().into_owned()
}
