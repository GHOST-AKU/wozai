//! Nicknames are carried in the origin-signed body, independently of private chat trust.
const PREFIX: &str = "[WoZai Mesh] ";

fn valid_nickname(name: &str) -> bool {
    !name.trim().is_empty()
        && name.len() <= 128
        && name.chars().count() <= 32
        && !name.chars().any(|c| {
            c.is_control()
                || matches!(c, '\u{061c}' | '\u{200e}' | '\u{200f}' |
                '\u{2028}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
        })
}

pub fn encode(body: &str, nickname: Option<&str>) -> String {
    match nickname.filter(|name| valid_nickname(name)) {
        Some(name) if !body.trim().is_empty() => format!("{PREFIX}{name}\n{body}"),
        _ => body.into(),
    }
}

pub fn decode(body: &str) -> (Option<&str>, &str) {
    match body
        .strip_prefix(PREFIX)
        .and_then(|text| text.split_once('\n'))
    {
        Some((name, text)) if valid_nickname(name) && !text.is_empty() => (Some(name), text),
        _ => (None, body),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn android_header_round_trips_without_interpreting_invalid_headers() {
        let wire = encode("你好\n🦊", Some("小明🫶"));
        assert_eq!(wire, "[WoZai Mesh] 小明🫶\n你好\n🦊");
        assert_eq!(decode(&wire), (Some("小明🫶"), "你好\n🦊"));
        for body in ["[WoZai Mesh] x\u{202e}\nhi", "[WoZai Mesh] x\n", "hello"] {
            assert_eq!(decode(body), (None, body));
        }
        assert_eq!(encode("hi", Some("first\nsecond")), "hi");
    }
}
