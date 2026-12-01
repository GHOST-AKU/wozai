//! Public executable contracts, without a network adapter or terminal emulator.
use std::process::Command;
fn bin() -> Command {
    Command::new(env!("CARGO_BIN_EXE_nearbyim"))
}
#[test]
fn help_completions_and_non_tty_are_plain() {
    let out = bin().arg("--help").output().unwrap();
    assert!(out.status.success());
    assert!(String::from_utf8_lossy(&out.stdout).contains("NearbyIM Terminal"));
    assert!(!out.stdout.contains(&27));
    for shell in ["bash", "zsh", "powershell"] {
        let out = bin().args(["completions", shell]).output().unwrap();
        assert!(out.status.success());
        assert!(!out.stdout.is_empty());
        let json = bin()
            .args(["--json", "completion", shell])
            .output()
            .unwrap();
        assert!(json.status.success());
        let value: serde_json::Value = serde_json::from_slice(&json.stdout).unwrap();
        assert_eq!(value["ok"], true);
        assert!(value["completion"].as_str().unwrap().contains("nearbyim"));
    }
    let out = bin().arg("--json").output().unwrap();
    assert_eq!(out.status.code(), Some(2));
    assert!(!out.stdout.contains(&27));
    let value: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(value["exit_code"], 2);
}

#[test]
fn localized_help_uses_explicit_profile_without_opening_it() {
    let d = tempfile::tempdir().unwrap();
    let profile = d.path().join("中文 profile");
    std::fs::create_dir(&profile).unwrap();
    for (language, expected) in [("zh-CN", "用法"), ("en", "Usage")] {
        std::fs::write(
            profile.join("config.json"),
            format!(r#"{{"language":"{language}"}}"#),
        )
        .unwrap();
        for args in [
            vec!["--help"],
            vec!["send", "--help"],
            vec!["files", "resume", "--help"],
            vec!["help", "identity"],
        ] {
            let out = bin()
                .env("LC_ALL", "zh_CN.UTF-8")
                .arg(format!("--profile={}", profile.display()))
                .args(args)
                .output()
                .unwrap();
            assert!(
                out.status.success(),
                "{}",
                String::from_utf8_lossy(&out.stderr)
            );
            let help = String::from_utf8_lossy(&out.stdout);
            assert!(help.contains(expected), "{help}");
            assert!(!out.stdout.contains(&27));
        }
    }
    assert_eq!(
        std::fs::read_dir(&profile).unwrap().count(),
        1,
        "Help must not create identity, lock or history files"
    );
    let missing = d.path().join("missing");
    let out = bin()
        .env("LC_ALL", "zh_CN.UTF-8")
        .args(["--profile", missing.to_str().unwrap(), "--help"])
        .output()
        .unwrap();
    assert!(String::from_utf8_lossy(&out.stdout).contains("用法"));
    assert!(!missing.exists());
}

#[test]
fn localized_help_covers_real_subcommands_and_keeps_command_names() {
    let d = tempfile::tempdir().unwrap();
    std::fs::write(d.path().join("config.json"), r#"{"language":"zh-CN"}"#).unwrap();
    for command in [
        "chat",
        "connect",
        "peers",
        "chats",
        "send",
        "files",
        "resume",
        "transfers",
        "listen",
        "identity",
        "avatar",
        "trust",
        "config",
        "status",
        "doctor",
        "completion",
    ] {
        let out = bin()
            .args(["--profile", d.path().to_str().unwrap(), command, "--help"])
            .output()
            .unwrap();
        assert!(out.status.success());
        let help = String::from_utf8_lossy(&out.stdout);
        assert!(help.contains("用法"), "{command}: {help}");
        assert!(help.contains(command), "{command}: {help}");
    }
}

#[test]
fn language_does_not_translate_json_codes_or_error_messages() {
    let d = tempfile::tempdir().unwrap();
    let mut errors = Vec::new();
    for language in ["en", "zh-CN"] {
        let path = d.path().join(language);
        assert!(
            bin()
                .args([
                    "--profile",
                    path.to_str().unwrap(),
                    "config",
                    "set",
                    "language",
                    language
                ])
                .output()
                .unwrap()
                .status
                .success()
        );
        let out = bin()
            .args([
                "--profile",
                path.to_str().unwrap(),
                "--json",
                "trust",
                "revoke",
                "unknown",
            ])
            .output()
            .unwrap();
        let value: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
        assert_eq!(out.status.code(), Some(6));
        assert_eq!(value["error"]["code"], "INTERACTION_REQUIRED");
        assert_eq!(value["status"], "error");
        errors.push(value["error"].clone());
    }
    assert_eq!(errors[0], errors[1]);
}
#[test]
fn avatar_selection_export_and_reset_are_persistent_without_a_listener() {
    let d = tempfile::tempdir().unwrap();
    let profile = d.path().join("profile");
    let source = d.path().join("portrait.png");
    image::RgbaImage::from_fn(40, 80, |x, y| image::Rgba([x as u8, y as u8, 33, 255]))
        .save(&source)
        .unwrap();
    let invoke = |args: &[&str]| {
        bin()
            .args(["--profile", profile.to_str().unwrap(), "--json"])
            .args(args)
            .output()
            .unwrap()
    };
    let out = invoke(&["avatar", "set", source.to_str().unwrap()]);
    assert!(
        out.status.success(),
        "{}",
        String::from_utf8_lossy(&out.stdout)
    );
    let selected: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(selected["avatar"]["width"], 256);
    assert_eq!(selected["avatar"]["height"], 256);
    let out = invoke(&["avatar", "show"]);
    let shown: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(shown["avatar"], selected["avatar"]);
    let exported = d.path().join("avatar.png");
    let out = invoke(&["avatar", "export", exported.to_str().unwrap()]);
    assert!(out.status.success());
    let png = std::fs::read(&exported).unwrap();
    assert!(png.starts_with(b"\x89PNG\r\n\x1a\n"));
    assert!(png.len() <= 128 * 1024);
    let out = invoke(&["avatar", "export", exported.to_str().unwrap()]);
    assert!(!out.status.success());
    assert_eq!(std::fs::read(&exported).unwrap(), png);
    std::fs::write(&source, b"not an image").unwrap();
    let out = invoke(&["avatar", "set", source.to_str().unwrap()]);
    assert!(!out.status.success());
    let out = invoke(&["avatar", "show"]);
    let after: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(after["avatar"], selected["avatar"]);
    let out = invoke(&["avatar", "reset"]);
    assert!(out.status.success());
    let reset: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(reset["avatar"]["hash"], "");
    assert!(reset["avatar"]["revision"].as_u64() > selected["avatar"]["revision"].as_u64());
}
#[test]
fn offline_identity_qr_roundtrip_does_not_change_trust() {
    let d = tempfile::tempdir().unwrap();
    let a = d.path().join("a");
    let b = d.path().join("b");
    let c = d.path().join("c");
    let identity = |path: &std::path::Path| -> serde_json::Value {
        let out = bin()
            .args([
                "--profile",
                path.to_str().unwrap(),
                "--json",
                "identity",
                "show",
            ])
            .output()
            .unwrap();
        assert!(out.status.success());
        serde_json::from_slice(&out.stdout).unwrap()
    };
    let aid = identity(&a);
    let bid = identity(&b);
    identity(&c);
    for path in [&a, &c] {
        let db = rusqlite::Connection::open(path.join("history.sqlite3")).unwrap();
        let peer = serde_json::json!({"id":bid["device_id"],"name":"QR peer","root":bid["public_key"],"remembered":false,"verified":false,"endpoint":"","capabilities":7});
        db.execute(
            "INSERT INTO peers VALUES(?,?)",
            rusqlite::params![bid["device_id"].as_str().unwrap(), peer.to_string()],
        )
        .unwrap();
    }
    let image = d.path().join("identity.png");
    let out = bin()
        .args([
            "--profile",
            a.to_str().unwrap(),
            "--json",
            "identity",
            "qr",
            bid["device_id"].as_str().unwrap(),
            "--output",
            image.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(
        out.status.success(),
        "{}",
        String::from_utf8_lossy(&out.stdout)
    );
    let qr: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(qr["qr_payload"].as_str().unwrap().len(), 74);
    for (profile, expected) in [(&a, true), (&c, false)] {
        let out = bin()
            .args([
                "--profile",
                profile.to_str().unwrap(),
                "--json",
                "identity",
                "check-qr",
                bid["device_id"].as_str().unwrap(),
                image.to_str().unwrap(),
            ])
            .output()
            .unwrap();
        assert!(out.status.success());
        let check: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
        assert_eq!(check["matches"], expected);
        assert_eq!(check["trust_changed"], false);
        let out = bin()
            .args([
                "--profile",
                profile.to_str().unwrap(),
                "--json",
                "peers",
                "show",
                bid["device_id"].as_str().unwrap(),
            ])
            .output()
            .unwrap();
        let peer: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
        assert_eq!(peer["peer"]["verified"], false);
    }
    let out = bin()
        .args([
            "--profile",
            a.to_str().unwrap(),
            "--json",
            "identity",
            "verify",
            bid["device_id"].as_str().unwrap(),
            "--qr",
            image.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert_eq!(out.status.code(), Some(6));
    assert!(!aid["public_key"].as_str().unwrap().is_empty());
}
#[test]
fn independent_profile_json_permissions_and_corruption() {
    let d = tempfile::tempdir().unwrap();
    let path = d.path().join("terminal-profile");
    let out = bin()
        .args(["--profile", path.to_str().unwrap(), "--json", "status"])
        .output()
        .unwrap();
    assert!(out.status.success());
    let value: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(value["protocol"], "NIM4");
    assert_eq!(value["client"], "NearbyIM Terminal");
    assert!(value.get("private_key").is_none());
    let id = value["device_id"].clone();
    let out = bin()
        .args(["--profile", path.to_str().unwrap(), "--json", "doctor"])
        .output()
        .unwrap();
    let value: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(id, value["device_id"]);
    std::fs::write(path.join("identity.json"), b"broken").unwrap();
    let out = bin()
        .args(["--profile", path.to_str().unwrap(), "--json", "status"])
        .output()
        .unwrap();
    assert!(!out.status.success());
    assert_eq!(
        std::fs::read(path.join("identity.json")).unwrap(),
        b"broken"
    );
}

#[test]
fn invalid_input_and_config_match_manual_contract() {
    let out = bin()
        .args([
            "--json",
            "send",
            "--address",
            "127.0.0.1:1",
            "--text",
            &"中".repeat(10923),
        ])
        .output()
        .unwrap();
    assert_eq!(out.status.code(), Some(2));
    let v: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(v["error"]["code"], "INVALID_INPUT");
    assert!(
        v["error"]["message"]
            .as_str()
            .unwrap()
            .contains("UTF-8 bytes")
    );
    let out = bin().args(["--json", "--does-not-exist"]).output().unwrap();
    assert_eq!(out.status.code(), Some(2));
    let v: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(v["schema"], 1);
    assert_eq!(v["ok"], false);
    let d = tempfile::tempdir().unwrap();
    let p = d.path().join("p");
    let profile = p.to_str().unwrap();
    let out = bin()
        .args([
            "--profile",
            profile,
            "--json",
            "config",
            "get",
            "lan_listen",
        ])
        .output()
        .unwrap();
    let v: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(
        v["value"], true,
        "New TUI profiles receive private chats by default"
    );
    let changed = bin()
        .args([
            "--profile",
            profile,
            "--json",
            "config",
            "set",
            "lan_listen",
            "false",
        ])
        .output()
        .unwrap();
    assert!(changed.status.success());
    let stored = bin()
        .args([
            "--profile",
            profile,
            "--json",
            "config",
            "get",
            "lan_listen",
        ])
        .output()
        .unwrap();
    let v: serde_json::Value = serde_json::from_slice(&stored.stdout).unwrap();
    assert_eq!(
        v["value"], false,
        "An explicit listener setting survives a restart"
    );
    let out = bin()
        .args([
            "--profile",
            profile,
            "--json",
            "config",
            "set",
            "color",
            "invalid",
        ])
        .output()
        .unwrap();
    assert_eq!(out.status.code(), Some(2));
    let out = bin()
        .args([
            "--profile",
            profile,
            "--json",
            "trust",
            "revoke",
            "11111111-2222-3333-4444-555555555555",
        ])
        .output()
        .unwrap();
    assert_eq!(out.status.code(), Some(6));
}

#[test]
#[ignore = "requires localhost sockets; run test-interop.sh"]
fn scripts_require_consent_and_only_return_saved_after_ack() {
    use std::{
        net::{TcpListener, TcpStream},
        process::Stdio,
        thread,
        time::{Duration, Instant},
    };
    fn identity(path: &std::path::Path) -> serde_json::Value {
        let out = bin()
            .args([
                "--profile",
                path.to_str().unwrap(),
                "--json",
                "identity",
                "show",
            ])
            .output()
            .unwrap();
        assert!(out.status.success());
        serde_json::from_slice(&out.stdout).unwrap()
    }
    let d = tempfile::tempdir().unwrap();
    let a = d.path().join("a");
    let b = d.path().join("b");
    let aid = identity(&a);
    let bid = identity(&b);
    let port = TcpListener::bind("127.0.0.1:0")
        .unwrap()
        .local_addr()
        .unwrap()
        .port();
    let address = format!("127.0.0.1:{port}");
    let mut server = bin()
        .args([
            "--profile",
            b.to_str().unwrap(),
            "--json",
            "--listen",
            &address,
            "--timeout",
            "0",
            "listen",
        ])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .unwrap();
    let deadline = Instant::now() + Duration::from_secs(5);
    while TcpStream::connect(&address).is_err() {
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(30));
    }
    let out = bin()
        .args([
            "--profile",
            a.to_str().unwrap(),
            "--json",
            "--address",
            &address,
            "send",
            "--text",
            "unknown must fail",
        ])
        .output()
        .unwrap();
    assert_eq!(
        out.status.code(),
        Some(6),
        "{}",
        String::from_utf8_lossy(&out.stdout)
    );
    let v: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(v["error"]["code"], "INTERACTION_REQUIRED");
    assert!(!out.stdout.contains(&27));
    server.kill().unwrap();
    server.wait().unwrap();
    // The harness provisions known fixture roots explicitly; the public client has no --yes trust bypass.
    for (path, remote, endpoint) in [(&a, &bid, address.clone()), (&b, &aid, String::new())] {
        let connection = rusqlite::Connection::open(path.join("history.sqlite3")).unwrap();
        let peer = serde_json::json!({"id":remote["device_id"],"name":"fixture","root":remote["public_key"],"remembered":true,"verified":false,"endpoint":endpoint});
        connection
            .execute(
                "INSERT INTO peers VALUES(?,?) ON CONFLICT(id) DO UPDATE SET value=excluded.value",
                rusqlite::params![remote["device_id"].as_str().unwrap(), peer.to_string()],
            )
            .unwrap();
    }
    let out = bin()
        .args([
            "--profile",
            b.to_str().unwrap(),
            "config",
            "set",
            "auto_receive_trusted",
            "true",
        ])
        .output()
        .unwrap();
    assert!(out.status.success());
    let mut server = bin()
        .args([
            "--profile",
            b.to_str().unwrap(),
            "--json",
            "--receive-dir",
            d.path().join("received").to_str().unwrap(),
            "--listen",
            &address,
            "--timeout",
            "0",
            "listen",
        ])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .unwrap();
    let deadline = Instant::now() + Duration::from_secs(5);
    while TcpStream::connect(&address).is_err() {
        assert!(Instant::now() < deadline);
        thread::sleep(Duration::from_millis(30));
    }
    let out = bin()
        .args([
            "--profile",
            a.to_str().unwrap(),
            "--json",
            "--address",
            &address,
            "send",
            bid["device_id"].as_str().unwrap(),
            "--text",
            "脚本 👩‍💻",
        ])
        .output()
        .unwrap();
    assert!(
        out.status.success(),
        "{}",
        String::from_utf8_lossy(&out.stdout)
    );
    let v: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(v["status"], "saved");
    assert_eq!(v["ok"], true);
    assert_eq!(v["operation"], "send_text");
    assert_eq!(v["read"], false);
    let file = d.path().join("source.bin");
    std::fs::write(&file, b"file\0data").unwrap();
    let out = bin()
        .args([
            "--profile",
            a.to_str().unwrap(),
            "--json",
            "--address",
            &address,
            "send",
            bid["device_id"].as_str().unwrap(),
            "--file",
            file.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(
        out.status.success(),
        "{}",
        String::from_utf8_lossy(&out.stdout)
    );
    let v: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(v["status"], "saved");
    assert_eq!(v["operation"], "send_file");
    let second = d.path().join("second.bin");
    std::fs::write(&second, [93u8; 8193]).unwrap();
    let out = bin()
        .args([
            "--profile",
            a.to_str().unwrap(),
            "--json",
            "--address",
            &address,
            "send",
            bid["device_id"].as_str().unwrap(),
            "--file",
            file.to_str().unwrap(),
            "--file",
            second.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(
        out.status.success(),
        "{}",
        String::from_utf8_lossy(&out.stdout)
    );
    let v: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(v["status"], "saved");
    assert_eq!(v["files"].as_array().unwrap().len(), 2);
    for record in v["files"].as_array().unwrap() {
        assert_eq!(record["state"], "saved");
    }
    let record = v["files"]
        .as_array()
        .unwrap()
        .iter()
        .find(|s| s["info"]["name"] == "second.bin")
        .unwrap();
    let exported = d.path().join("exported.bin");
    let out = bin()
        .args([
            "--profile",
            a.to_str().unwrap(),
            "--json",
            "files",
            "export",
            record["info"]["id"].as_str().unwrap(),
            exported.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(
        out.status.success(),
        "{}",
        String::from_utf8_lossy(&out.stdout)
    );
    assert_eq!(std::fs::read(&exported).unwrap(), [93u8; 8193]);
    server.kill().unwrap();
    server.wait().unwrap();
}

#[test]
fn five_languages_cover_human_status_errors_and_stable_json() {
    let d = tempfile::tempdir().unwrap();
    for (language, heading, history, error) in [
        ("en", "Usage", "History is not encrypted", "interactive"),
        ("zh-CN", "用法", "本地历史记录未额外加密", "交互式"),
        ("zh-Hant", "用法", "本地歷史記錄未額外加密", "互動式"),
        ("ja", "使い方", "保存履歴は暗号化されません", "対話的"),
        ("ko", "사용법", "로컬 기록은 암호화되지 않습니다", "대화형"),
    ] {
        let profile = d.path().join(language);
        let path = profile.to_str().unwrap();
        assert!(
            bin()
                .args(["--profile", path, "config", "set", "language", language])
                .output()
                .unwrap()
                .status
                .success()
        );
        let help = bin().args(["--profile", path, "--help"]).output().unwrap();
        assert!(String::from_utf8_lossy(&help.stdout).contains(heading));
        let status = bin().args(["--profile", path, "status"]).output().unwrap();
        assert!(
            String::from_utf8_lossy(&status.stdout).contains(history),
            "{}",
            String::from_utf8_lossy(&status.stdout)
        );
        let failed = bin()
            .args(["--profile", path, "trust", "revoke", "unknown"])
            .output()
            .unwrap();
        assert_eq!(failed.status.code(), Some(6));
        assert!(
            String::from_utf8_lossy(&failed.stderr).contains(error),
            "{}",
            String::from_utf8_lossy(&failed.stderr)
        );
        let json = bin()
            .args(["--profile", path, "--json", "trust", "revoke", "unknown"])
            .output()
            .unwrap();
        let value: serde_json::Value = serde_json::from_slice(&json.stdout).unwrap();
        assert_eq!(value["error"]["code"], "INTERACTION_REQUIRED");
        assert_eq!(
            value["error"]["message"],
            "trust changes require interactive comparison/confirmation"
        );
    }
}
