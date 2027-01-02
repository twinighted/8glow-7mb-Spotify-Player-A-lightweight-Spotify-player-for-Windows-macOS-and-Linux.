//! Pure helpers for the catalog data layer (query strings, GraphQL wrappers
//! and small Web API JSON conversions). Kept free of the engine feature so
//! `cargo test --no-default-features` runs their tests on the host.
#![cfg_attr(not(feature = "engine"), allow(dead_code))]

use serde_json::Value;

/// Extracts and percent-decodes one query parameter (`+` is a space).
pub(crate) fn query_param(query: &str, key: &str) -> Option<String> {
    for part in query.split('&') {
        if part.is_empty() {
            continue;
        }
        let (k, v) = match part.split_once('=') {
            Some((k, v)) => (k, v),
            None => (part, ""),
        };
        let key_match = if k.as_bytes().iter().any(|b| *b == b'%' || *b == b'+') {
            pct_decode(k) == key
        } else {
            k == key
        };
        if key_match {
            return Some(pct_decode(v));
        }
    }
    None
}

pub(crate) fn pct_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    if !bytes.iter().any(|b| *b == b'%' || *b == b'+') {
        return input.to_string();
    }
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b'%' if i + 2 < bytes.len() => {
                let hex = |b: u8| match b {
                    b'0'..=b'9' => Some(b - b'0'),
                    b'a'..=b'f' => Some(b - b'a' + 10),
                    b'A'..=b'F' => Some(b - b'A' + 10),
                    _ => None,
                };
                match (hex(bytes[i + 1]), hex(bytes[i + 2])) {
                    (Some(hi), Some(lo)) => {
                        out.push((hi << 4) | lo);
                        i += 3;
                    }
                    _ => {
                        out.push(bytes[i]);
                        i += 1;
                    }
                }
            }
            b => {
                out.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// `spotify:track:<id>` for a bare id (already-prefixed URIs stay unchanged).
pub(crate) fn track_uri(id: &str) -> String {
    let id = id.trim();
    if id.starts_with("spotify:track:") {
        id.to_string()
    } else if id.is_empty() {
        String::new()
    } else {
        format!("spotify:track:{id}")
    }
}

/// The id part of a Spotify URI with the given prefix.
pub(crate) fn id_from_uri(uri: &str, prefix: &str) -> String {
    uri.strip_prefix(prefix)
        .unwrap_or(uri)
        .split('?')
        .next()
        .unwrap_or("")
        .to_string()
}

/// `#rrggbb` for a catalog color, or an empty string when Spotify gave none.
pub(crate) fn color_hex(color: Option<u32>) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    match color {
        Some(c) => {
            let c = c & 0x00ff_ffff;
            let mut out = [0u8; 7];
            out[0] = b'#';
            for i in 0..6 {
                out[1 + i] = HEX[((c >> (20 - i * 4)) & 0x0f) as usize];
            }
            String::from_utf8(out.to_vec()).unwrap_or_default()
        }
        None => String::new(),
    }
}

/// `userTopContent` wraps each item in `data` (and some schema versions in
/// `track` or `trackUnion`). Peel those wrappers until the track object.
pub(crate) fn unwrap_top_track(mut d: &Value) -> &Value {
    for _ in 0..4 {
        let has_track_uri = d
            .get("uri")
            .or_else(|| d.get("_uri"))
            .and_then(Value::as_str)
            .is_some_and(|u| u.starts_with("spotify:track:"));
        if has_track_uri {
            break;
        }
        if let Some(inner) = d.get("data").filter(|v| v.is_object()) {
            d = inner;
            continue;
        }
        if let Some(inner) = d
            .get("track")
            .or_else(|| d.get("trackUnion"))
            .filter(|v| v.is_object())
        {
            d = inner;
            continue;
        }
        break;
    }
    d
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn query_params_decode_plus_and_percent() {
        assert_eq!(query_param("q=night+drive&limit=12", "q").as_deref(), Some("night drive"));
        assert_eq!(query_param("q=caf%C3%A9&type=track", "q").as_deref(), Some("café"));
        assert_eq!(query_param("q=a%2Bb", "q").as_deref(), Some("a+b"));
        assert_eq!(query_param("ids=abc%2Cdef", "ids").as_deref(), Some("abc,def"));
        assert_eq!(query_param("a=1&b=2", "c"), None);
    }

    #[test]
    fn uri_helpers_accept_bare_ids_and_full_uris() {
        assert_eq!(track_uri("abc123"), "spotify:track:abc123");
        assert_eq!(track_uri("spotify:track:abc123"), "spotify:track:abc123");
        assert_eq!(track_uri("  "), "");
        assert_eq!(id_from_uri("spotify:track:abc123", "spotify:track:"), "abc123");
        assert_eq!(id_from_uri("spotify:playlist:xyz?si=1", "spotify:playlist:"), "xyz");
    }

    #[test]
    fn colors_format_as_six_digit_hex() {
        assert_eq!(color_hex(Some(0x1ed760)), "#1ed760");
        assert_eq!(color_hex(Some(0xff00ab12)), "#00ab12");
        assert_eq!(color_hex(None), "");
    }

    #[test]
    fn top_track_wrappers_are_peeled_for_each_known_shape() {
        let direct = json!({ "uri": "spotify:track:a", "name": "A" });
        assert_eq!(unwrap_top_track(&direct)["name"], json!("A"));

        let with_data = json!({ "data": { "__typename": "Track", "uri": "spotify:track:b", "name": "B" } });
        assert_eq!(unwrap_top_track(&with_data)["name"], json!("B"));

        let with_track = json!({ "track": { "uri": "spotify:track:c", "name": "C" } });
        assert_eq!(unwrap_top_track(&with_track)["name"], json!("C"));

        let nested = json!({ "data": { "__typename": "Track", "trackUnion": { "uri": "spotify:track:d", "name": "D" } } });
        assert_eq!(unwrap_top_track(&nested)["name"], json!("D"));

        let wrapped_track = json!({ "data": { "track": { "_uri": "spotify:track:e", "name": "E" } } });
        assert_eq!(unwrap_top_track(&wrapped_track)["name"], json!("E"));

        let episode = json!({ "data": { "uri": "spotify:episode:x", "name": "Podcast" } });
        assert_eq!(unwrap_top_track(&episode)["uri"], json!("spotify:episode:x"));
    }
}
