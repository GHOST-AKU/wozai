use crate::ui::Editor;
use anyhow::{Context, Result, ensure};
use nearby_mesh::{public_text, runtime};
use serde_json::{Value, json};
use std::{
    collections::{HashSet, VecDeque},
    path::PathBuf,
    sync::mpsc::{self, Receiver, SyncSender},
    time::{Duration, Instant},
};

pub struct Line {
    pub id: String,
    pub author: String,
    pub text: String,
    pub time: u64,
    pub state: &'static str,
}

pub struct Room {
    commands: SyncSender<Value>,
    events: Receiver<Value>,
    pending: Option<(String, String, Instant)>,
    pub editor: Editor,
    pub messages: VecDeque<Line>,
    pub neighbors: HashSet<String>,
    pub phase: &'static str,
}

impl Room {
    pub fn start(state: PathBuf) -> Self {
        let (commands, input) = mpsc::sync_channel(8);
        let (output, events) = mpsc::sync_channel(64);
        std::thread::spawn(move || {
            let options = runtime::Options {
                state,
                listen: ([0, 0, 0, 0], 0).into(),
                peers: Vec::new(),
                relay: true,
                discover: true,
            };
            let result = runtime::run(options, input, |event| {
                let _ = output.send(event);
            });
            if result.is_err() {
                let _ = output.send(json!({"event":"stopped"}));
            }
        });
        Self {
            commands,
            events,
            pending: None,
            editor: Default::default(),
            messages: VecDeque::new(),
            neighbors: HashSet::new(),
            phase: "mesh.starting",
        }
    }

    pub fn limit(nickname: &str) -> usize {
        2048 - (public_text::encode("x", Some(nickname)).len() - 1)
    }

    pub fn send(&mut self, nickname: &str) -> Result<()> {
        ensure!(self.phase == "mesh.active", "Nearby is unavailable");
        ensure!(
            self.pending.is_none(),
            "Nearby is still queuing the last message"
        );
        let text = &self.editor.text;
        ensure!(
            !text.trim().is_empty() && text.len() <= Self::limit(nickname),
            "Invalid public message"
        );
        let request = uuid::Uuid::new_v4().to_string();
        self.commands
            .try_send(json!({
                "cmd":"send","text":text,"nickname":nickname,"request":request,"ttl":60,"hops":4
            }))
            .context("Nearby command could not be queued")?;
        self.pending = Some((request, text.clone(), Instant::now()));
        Ok(())
    }

    pub fn poll(&mut self) -> bool {
        let mut updated = false;
        for _ in 0..32 {
            let Ok(event) = self.events.try_recv() else {
                break;
            };
            self.apply(event);
            updated = true;
        }
        if self
            .pending
            .as_ref()
            .is_some_and(|(_, _, since)| since.elapsed() >= Duration::from_secs(5))
        {
            self.pending.take();
            updated = true;
        }
        updated
    }

    fn apply(&mut self, event: Value) {
        let get = |field: &str| event[field].as_str().unwrap_or("");
        let id = get("id");
        let (author, text, state) = match get("event") {
            "ready" => {
                self.phase = "mesh.active";
                return;
            }
            "stopped" => {
                self.phase = "mesh.unavailable";
                self.neighbors.clear();
                self.pending.take();
                for line in &mut self.messages {
                    if line.state == "mesh.queued" {
                        line.state = "mesh.expired";
                    }
                }
                return;
            }
            "neighbor_up" => {
                self.neighbors.insert(get("peer").into());
                return;
            }
            "neighbor_down" => {
                self.neighbors.remove(get("peer"));
                return;
            }
            "queued" | "error"
                if self
                    .pending
                    .as_ref()
                    .is_some_and(|(request, _, _)| request == get("request")) =>
            {
                let (_, text, _) = self.pending.take().unwrap();
                if get("event") == "error" {
                    return;
                }
                if self.editor.text == text {
                    self.editor = Editor::default();
                }
                (String::new(), text, "mesh.queued")
            }
            "message" => {
                let origin = event["path"][0].as_str().unwrap_or("");
                (
                    event["nickname"]
                        .as_str()
                        .unwrap_or_else(|| origin.get(..8).unwrap_or(origin))
                        .into(),
                    get("text").into(),
                    "mesh.received",
                )
            }
            "handed" | "expired" => {
                if let Some(line) = self.messages.iter_mut().find(|line| line.id == id) {
                    line.state = if get("event") == "handed" {
                        "mesh.handed"
                    } else {
                        "mesh.expired"
                    };
                }
                return;
            }
            _ => return,
        };
        if self.messages.iter().any(|line| line.id == id) {
            return;
        }
        self.messages.push_back(Line {
            id: id.into(),
            author,
            text,
            time: crate::profile::now(),
            state,
        });
        if self.messages.len() > 200 {
            self.messages.pop_front();
        }
    }
}
