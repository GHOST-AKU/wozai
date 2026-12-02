#![cfg_attr(target_os = "windows", windows_subsystem = "windows")]

use nearby_mesh::runtime;
use serde_json::{Value, json};
use slint::{ComponentHandle, Image, Model, SharedString, Timer, TimerMode, VecModel};
use std::{
    cell::RefCell,
    io::{self, Write},
    net::SocketAddr,
    path::{Path, PathBuf},
    rc::Rc,
    sync::mpsc::{self, Receiver, SyncSender},
    thread::JoinHandle,
    time::Duration,
};

slint::include_modules!();

const NICKNAME: &str = "Windows UI Lab";
const PUBLIC_LIMIT: usize = 200;
const ATTACHMENT_IMAGE_EXTENSIONS: &[&str] = &["png", "jpg", "jpeg", "bmp", "gif"];

struct Thread {
    card: ChatThread,
    messages: Rc<VecModel<ChatLine>>,
    draft: SharedString,
}

struct ConversationState {
    threads: Vec<Thread>,
    nearby: Rc<VecModel<ChatLine>>,
    public_draft: SharedString,
    selected: usize,
    in_nearby: bool,
    room: Option<MeshRoom>,
    ready: bool,
    pending: Option<SharedString>,
}

struct MeshRoom {
    commands: Option<SyncSender<Value>>,
    events: Option<Receiver<Value>>,
    worker: Option<JoinHandle<()>>,
}

impl MeshRoom {
    fn start() -> io::Result<Self> {
        let profile = tempfile::Builder::new().prefix("wozai-ui-lab-").tempdir()?;
        let (commands, input) = mpsc::sync_channel(8);
        let (output, events) = mpsc::sync_channel(64);
        let peers = std::env::var("WOZAI_UI_PEER")
            .ok()
            .and_then(|value| value.parse::<SocketAddr>().ok())
            .filter(|address| address.ip().is_loopback())
            .into_iter()
            .collect();
        let worker = std::thread::Builder::new().name("nearby-mesh".into()).spawn(move || {
            let options = runtime::Options {
                state: profile.path().to_owned(),
                listen: ([127, 0, 0, 1], 0).into(),
                peers,
                relay: false,
                discover: false,
            };
            let result = runtime::run(options, input, |event| {
                if matches!(
                    event["event"].as_str(),
                    Some("ready" | "message" | "queued" | "error")
                ) {
                    let _ = output.send(event);
                }
            });
            if result.is_err() {
                let _ = output.send(json!({"event": "stopped"}));
            }
        })?;
        Ok(Self { commands: Some(commands), events: Some(events), worker: Some(worker) })
    }
}

impl Drop for MeshRoom {
    fn drop(&mut self) {
        // Close both channels before joining so a full event queue cannot block shutdown.
        drop(self.events.take());
        drop(self.commands.take());
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

impl ConversationState {
    fn new(assets: &Path) -> io::Result<Self> {
        let history = std::fs::read_to_string(assets.join("history.tsv"))?;
        let rows = history
            .lines()
            .filter_map(|line| {
                let mut fields = line.splitn(3, '\t');
                let (kind, stamp, body) = (fields.next()?, fields.next()?, fields.next()?);
                Some(match kind {
                    "image" => attachment(&assets.join("wozai.png"), body, stamp, "林间"),
                    "file" => attachment(&assets.join(body), body, stamp, "林间"),
                    _ => message(kind, stamp, body, ""),
                })
            })
            .collect();
        let threads = [
            ("林", "林间", "文件也在这里。晚点我们再从附近发几条消息。", "10:27", rows),
            (
                "安",
                "安宁",
                "收到，晚点聊。",
                "昨天",
                sample("安宁", "收到，晚点聊。"),
            ),
            (
                "我",
                "我的电脑",
                "明天把原图传到电脑。",
                "11月21日",
                sample("我的电脑", "明天把原图传到电脑。"),
            ),
        ]
        .into_iter()
        .enumerate()
        .map(|(key, (initial, title, summary, stamp, messages))| Thread {
            card: ChatThread {
                key: key as i32,
                initial: initial.into(),
                title: title.into(),
                summary: summary.into(),
                stamp: stamp.into(),
            },
            messages: Rc::new(VecModel::from(messages)),
            draft: SharedString::default(),
        })
        .collect();
        Ok(Self {
            threads,
            nearby: Rc::new(VecModel::default()),
            public_draft: SharedString::default(),
            selected: 0,
            in_nearby: false,
            room: None,
            ready: false,
            pending: None,
        })
    }

    fn filter(&self, window: &ChatWindow, query: &str) {
        let query = query.trim().to_lowercase();
        let cards: Vec<_> = self
            .threads
            .iter()
            .map(|thread| &thread.card)
            .filter(|card| {
                card.title.to_lowercase().contains(&query) || card.summary.to_lowercase().contains(&query)
            })
            .cloned()
            .collect();
        window.set_threads(Rc::new(VecModel::from(cards)).into());
    }

    fn show(&mut self, window: &ChatWindow, nearby: bool, selected: usize) {
        if self.in_nearby {
            self.public_draft = window.get_draft();
        } else {
            self.threads[self.selected].draft = window.get_draft();
        }
        self.in_nearby = nearby;
        self.selected = selected;
        if nearby && self.room.is_none() {
            self.room = MeshRoom::start().ok();
        }
        let thread = &self.threads[self.selected];
        window.set_nearby(nearby);
        window.set_active_thread(self.selected as i32);
        window.set_thread_title(if nearby { "附近".into() } else { thread.card.title.clone() });
        window.set_status(if nearby { self.nearby_status() } else { "本机聊天样例" }.into());
        let (messages, draft) = if nearby {
            (&self.nearby, &self.public_draft)
        } else {
            (&thread.messages, &thread.draft)
        };
        window.set_messages(messages.clone().into());
        window.set_draft(draft.clone());
        window.invoke_focus_conversation();
        window.invoke_jump_latest();
    }

    fn nearby_status(&self) -> &'static str {
        if self.ready {
            "本机回环 · 公开消息"
        } else if self.room.is_some() {
            "正在启动本机回环…"
        } else {
            "附近已停止"
        }
    }

    fn send(&mut self, window: &ChatWindow, value: SharedString) {
        let text = value.trim();
        if text.is_empty() {
            return;
        }
        if text.len() > if self.in_nearby { 512 } else { 2048 } {
            window.set_status("消息太长 · 输入内容已保留".into());
            return;
        }
        if !self.in_nearby {
            self.threads[self.selected]
                .messages
                .push(message("outgoing", &stamp(), text, ""));
            window.set_draft("".into());
            window.invoke_focus_conversation();
            window.invoke_jump_latest();
            return;
        }
        if !self.ready || self.pending.is_some() {
            return;
        }
        let Some(commands) = self.room.as_ref().and_then(|room| room.commands.as_ref()) else { return };
        if commands.try_send(json!({
            "cmd": "send", "nickname": NICKNAME, "text": text, "ttl": 60, "hops": 4, "request": "ui"
        })).is_ok() {
            self.pending = Some(value);
        } else {
            window.set_status("消息未排队 · 输入内容已保留".into());
        }
    }

    fn add_public(&self, window: &ChatWindow, item: ChatLine, own: bool) {
        let follow = own || window.get_at_end();
        if self.nearby.row_count() == PUBLIC_LIMIT {
            self.nearby.remove(0);
        }
        self.nearby.push(item);
        if self.in_nearby {
            if follow {
                window.invoke_jump_latest();
            } else {
                window.invoke_suggest_latest();
            }
        }
    }

    fn poll(&mut self, window: &ChatWindow) {
        for _ in 0..24 {
            let event = self.room.as_ref().and_then(|room| room.events.as_ref()).map(Receiver::try_recv);
            let event = match event {
                Some(Ok(event)) => event,
                Some(Err(mpsc::TryRecvError::Disconnected)) => json!({"event":"stopped"}),
                _ => return,
            };
            match event["event"].as_str() {
                Some("ready") => {
                    self.ready = true;
                    if self.in_nearby {
                        window.set_status(self.nearby_status().into());
                    }
                    observed("ready");
                }
                Some("message") => {
                    let body = event["text"].as_str().unwrap_or("");
                    let author = event["nickname"].as_str().unwrap_or("附近设备");
                    self.add_public(window, message("incoming", &stamp(), body, author), false);
                    observed(&format!("received|{body}"));
                }
                Some("queued") => {
                    if let Some(value) = self.pending.take() {
                        self.add_public(window, message("outgoing", &stamp(), value.trim(), ""), true);
                        if self.in_nearby && window.get_draft() == value {
                            window.set_draft("".into());
                        } else if !self.in_nearby && self.public_draft == value {
                            self.public_draft = "".into();
                        }
                    }
                }
                Some("error") => {
                    self.pending.take();
                    if self.in_nearby {
                        window.set_status("消息未排队 · 输入内容已保留".into());
                    }
                }
                Some("stopped") => {
                    self.ready = false;
                    self.pending.take();
                    self.room.take();
                    if self.in_nearby {
                        window.set_status(self.nearby_status().into());
                    }
                    return;
                }
                _ => {}
            }
        }
    }
}

fn sample(author: &str, body: &str) -> Vec<ChatLine> {
    vec![
        message("date", "", "较早", ""),
        message("incoming", "10:12", body, author),
    ]
}

fn message(kind: &str, stamp: &str, body: &str, author: &str) -> ChatLine {
    ChatLine {
        kind: kind.into(),
        author: author.into(),
        body: body.into(),
        stamp: stamp.into(),
        ..Default::default()
    }
}

fn attachment(path: &Path, name: &str, stamp: &str, author: &str) -> ChatLine {
    let photo = path
        .extension()
        .and_then(|extension| extension.to_str())
        .filter(|extension| ATTACHMENT_IMAGE_EXTENSIONS.iter().any(|kind| kind.eq_ignore_ascii_case(extension)))
        .and_then(|_| Image::load_from_path(path).ok());
    ChatLine {
        path: path.to_string_lossy().as_ref().into(),
        kind: if photo.is_some() { "image" } else { "file" }.into(),
        photo: photo.unwrap_or_default(),
        ..message("file", stamp, name, author)
    }
}

fn observed(line: &str) {
    if let Some(directory) = std::env::var_os("WOZAI_UI_PROBE_DIR")
        && let Ok(mut file) = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(PathBuf::from(directory).join("observed.txt"))
    {
        let _ = writeln!(file, "{}", line.replace(['\r', '\n'], " "));
    }
}

fn stamp() -> String {
    chrono::Local::now().format("%H:%M").to_string()
}

fn pick_file() -> Option<PathBuf> {
    #[cfg(windows)]
    return rfd::FileDialog::new().set_title("选择图片或文件").pick_file();
    #[cfg(not(windows))]
    None
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    slint::BackendSelector::new()
        .backend_name("winit".into())
        .renderer_name("software".into())
        .select()?;
    let window = ChatWindow::new()?;
    let assets = std::env::current_exe()?.with_file_name("assets");
    let state = Rc::new(RefCell::new(ConversationState::new(&assets)?));
    state.borrow().filter(&window, "");
    state.borrow_mut().show(&window, false, 0);
    window.set_probe(std::env::var_os("WOZAI_UI_PROBE_DIR").is_some());

    let app = window.as_weak();
    let data = state.clone();
    window.on_page(move |nearby| {
        let mut data = data.borrow_mut();
        let selected = data.selected;
        if let Some(window) = app.upgrade() {
            data.show(&window, nearby, selected);
        }
    });
    let app = window.as_weak();
    let data = state.clone();
    window.on_choose_thread(move |index| {
        if let Some(window) = app.upgrade() {
            data.borrow_mut().show(&window, false, index as usize);
        }
    });
    let app = window.as_weak();
    let data = state.clone();
    window.on_search(move |query| {
        if let Some(window) = app.upgrade() {
            data.borrow().filter(&window, &query);
        }
    });
    let app = window.as_weak();
    let data = state.clone();
    window.on_send(move |value| {
        if let Some(window) = app.upgrade() {
            data.borrow_mut().send(&window, value);
        }
    });
    let app = window.as_weak();
    let data = state.clone();
    window.on_attach(move || {
        let Some(window) = app.upgrade() else { return };
        let Some(path) = pick_file() else { return };
        let data = data.borrow();
        let name = path.file_name().unwrap_or_default().to_string_lossy();
        data.threads[data.selected].messages.push(attachment(&path, &name, &stamp(), "我"));
        window.invoke_focus_conversation();
        window.invoke_jump_latest();
    });

    window.on_theme_changed(|dark| observed(if dark { "theme-dark" } else { "theme-light" }));
    window.on_sidebar_mode(|compact| {
        observed(if compact { "sidebar-compact" } else { "sidebar-wide" })
    });
    window.on_scroll_observed(|| observed("history-scrolled"));
    window.on_preview_opened(|| observed("preview-open"));

    let timer = Timer::default();
    let app = window.as_weak();
    let data = state.clone();
    timer.start(TimerMode::Repeated, Duration::from_millis(35), move || {
        if let Some(window) = app.upgrade() {
            data.borrow_mut().poll(&window);
        }
    });

    let app = window.as_weak();
    let count = state.borrow().threads[0].messages.row_count();
    Timer::single_shot(Duration::from_millis(70), move || {
        if let Some(window) = app.upgrade() {
            window.invoke_jump_latest();
            if window.get_probe() {
                observed(&format!("chat-ready|{count}"));
            }
        }
    });
    let result = window.run();
    timer.stop();
    state.borrow_mut().room.take();
    result?;
    Ok(())
}
