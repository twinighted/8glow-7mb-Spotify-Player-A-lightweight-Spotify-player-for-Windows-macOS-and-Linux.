//! Catalog data for the phone screens, served through the same desktop
//! Pathfinder / spclient endpoints that the Rustify fork uses.
//!
//! The phone signs in with the desktop pairing client id. Spotify rate-limits
//! that client on the public Web API (`api.spotify.com/v1`), so every call
//! there answers HTTP 429 even right after a fresh sign-in. The fork already
//! loads Home, Search, Library and detail pages through `api-partner` GraphQL
//! and `spclient` instead; this module maps those results to the small Web API
//! shaped JSON that the Kotlin shell parses.

use rustify_core::actions;
use rustify_core::catalog::{
    self, AlbumPage, ArtistPage, Card, EntityKind, ImageSet, LibraryItem, LibraryKind,
    PlaylistPage, RecentItem, Track,
};
use rustify_core::{ApiClient, Pathfinder, SpClient, SpotifyError};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::time::Duration;

use crate::data_format::{color_hex, id_from_uri, query_param, track_uri, unwrap_top_track};
use crate::engine::DataContext;

/// One catalog call must not hold the shared Repo executor for long; a stuck
/// connection or GraphQL page answers with the normal retry card instead.
const DATA_TIMEOUT: Duration = Duration::from_secs(15);
/// Never walk more than this many `libraryV3` pages (100 entries each) for one
/// list. Accounts with few playlists/albums/artists stop after three requests.
const MAX_LIBRARY_PAGES: usize = 3;
/// Recently-played metadata is optional polish: it gets a small budget and then
/// falls back to the recent entry itself, without detached background tasks.
const RECENT_META_BUDGET: Duration = Duration::from_secs(8);
const RECENT_META_TIMEOUT: Duration = Duration::from_secs(2);

/// Handles a request that the catalog layer can serve. Returns `None` for
/// paths this module does not know, so the caller can fall back.
pub fn request(method: &str, path: &str, body: &str) -> Option<String> {
    let method = method.trim().to_ascii_uppercase();
    let (route, query) = match path.split_once('?') {
        Some((r, q)) => (r, q),
        None => (path, ""),
    };
    let known = matches!(
        (method.as_str(), route),
        ("GET", "/me")
            | ("GET", "/me/player/recently-played")
            | ("GET", "/me/top/tracks")
            | ("GET", "/me/playlists")
            | ("GET", "/me/tracks")
            | ("GET", "/me/albums")
            | ("GET", "/me/following")
            | ("GET", "/search")
            | ("GET", "/me/tracks/contains")
            | ("PUT", "/me/tracks")
            | ("DELETE", "/me/tracks")
            | ("POST", "/me/playlists")
    ) || (method == "POST"
        && route.starts_with("/playlists/")
        && route.ends_with("/tracks"))
        || (method == "DELETE"
            && route.starts_with("/playlists/")
            && route.ends_with("/tracks"))
        || (method == "PUT"
            && route.starts_with("/playlists/")
            && route.ends_with("/tracks/reorder"))
        || (method == "GET"
            && (route.starts_with("/playlists/")
                || route.starts_with("/albums/")
                || route.starts_with("/artists/")));
    if !known {
        return None;
    }
    let Some(ctx) = crate::engine::data_context() else {
        return Some(
            json!({ "ok": false, "status": 401, "error": "Sign in with Spotify first." }).to_string(),
        );
    };
    let out = ctx.handle.clone().block_on(serve(ctx, &method, route, query, body));
    Some(out)
}

async fn serve(ctx: DataContext, method: &str, route: &str, query: &str, body: &str) -> String {
    let generation = ctx.generation;
    match tokio::time::timeout(DATA_TIMEOUT, serve_data(ctx, method, route, query, body)).await {
        Ok(Ok(data)) => json!({ "ok": true, "status": 200, "data": data }).to_string(),
        Ok(Err(e)) => fail(generation, &e),
        Err(_) => fail(
            generation,
            &SpotifyError::Status { status: 0, body: "timed out".into() },
        ),
    }
}

async fn serve_data(
    ctx: DataContext,
    method: &str,
    route: &str,
    query: &str,
    body: &str,
) -> Result<Value, SpotifyError> {
    let api = ApiClient::from_session(&ctx.session);
    let sp = SpClient::new(api.clone());
    let pf = Pathfinder::new(api.clone());
    let viewer = if ctx.username.is_empty() {
        None
    } else {
        Some(ctx.username.as_str())
    };
    let default_limit = if route.starts_with("/playlists/") { 100 } else { 20 };
    let limit = query_param(query, "limit")
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(default_limit)
        .clamp(1, 100);

    match (method, route) {
        ("GET", "/me") => {
            let mut id = ctx.username.clone();
            let mut display = ctx.username.clone();
            let mut uri = if id.is_empty() {
                String::new()
            } else {
                format!("spotify:user:{id}")
            };
            // A display name is cosmetic: if the profile query fails or the
            // account has no name, the pairing username is still returned.
            if let Ok(p) = actions::load_profile(&api).await {
                if !p.username.is_empty() {
                    id = p.username;
                }
                if !p.display_name.is_empty() {
                    display = p.display_name;
                }
                if !p.uri.is_empty() {
                    uri = p.uri;
                } else if uri.is_empty() && !id.is_empty() {
                    uri = format!("spotify:user:{id}");
                }
            }
            Ok(json!({ "id": id, "uri": uri, "display_name": display }))
        }
        ("GET", "/me/player/recently-played") => {
            let items = recent_tracks_json(&pf, limit as usize).await?;
            Ok(json!({ "items": items }))
        }
        ("GET", "/me/top/tracks") => {
            let range = match query_param(query, "time_range").as_deref() {
                Some("long_term") => "LONG_TERM",
                Some("short_term") => "SHORT_TERM",
                _ => "MEDIUM_TERM",
            };
            let tracks = top_tracks(&pf, range, limit).await?;
            Ok(json!({ "items": tracks.iter().map(track_json).collect::<Vec<_>>() }))
        }
        ("GET", "/me/playlists") => {
            let items = library_items(&pf, viewer, LibraryKind::Playlist, limit as usize).await?;
            Ok(json!({
                "items": items.iter().map(library_playlist_json).collect::<Vec<_>>()
            }))
        }
        ("GET", "/me/albums") => {
            let items = library_items(&pf, viewer, LibraryKind::Album, limit as usize).await?;
            Ok(json!({
                "items": items.iter().map(|it| json!({ "album": library_album_json(it) })).collect::<Vec<_>>()
            }))
        }
        ("GET", "/me/following") => {
            let items = library_items(&pf, viewer, LibraryKind::Artist, limit as usize).await?;
            Ok(json!({
                "artists": { "items": items.iter().map(library_artist_json).collect::<Vec<_>>() }
            }))
        }
        ("GET", "/me/tracks") => {
            let tracks = liked_tracks(&pf, &sp, &api, viewer, limit).await?;
            Ok(json!({ "items": tracks.iter().map(track_json).collect::<Vec<_>>() }))
        }
        ("GET", "/search") => {
            let q = query_param(query, "q").unwrap_or_default();
            if q.trim().is_empty() {
                Ok(json!({
                    "tracks": { "items": [] },
                    "artists": { "items": [] },
                    "albums": { "items": [] },
                    "playlists": { "items": [] }
                }))
            } else {
                let data = catalog::load_search(&pf, q.trim()).await?;
                let n = limit as usize;
                Ok(json!({
                    "tracks": { "items": data.tracks.iter().take(n).map(track_json).collect::<Vec<_>>() },
                    "artists": { "items": data.artists.iter().take(n).map(card_artist_json).collect::<Vec<_>>() },
                    "albums": { "items": data.albums.iter().take(n).map(card_album_json).collect::<Vec<_>>() },
                    "playlists": { "items": data.playlists.iter().take(n).map(card_playlist_json).collect::<Vec<_>>() },
                }))
            }
        }
        ("GET", "/me/tracks/contains") => {
            let ids = query_param(query, "ids").unwrap_or_default();
            let uris: Vec<String> = ids
                .split(',')
                .map(|id| id.trim())
                .filter(|id| !id.is_empty())
                .map(track_uri)
                .collect();
            let found = actions::are_in_library(&api, &uris).await?;
            Ok(json!(found.iter().map(|(_, saved)| *saved).collect::<Vec<_>>()))
        }
        ("PUT", "/me/tracks") => {
            let ids = query_param(query, "ids").unwrap_or_default();
            let uris: Vec<String> = ids
                .split(',')
                .map(track_uri)
                .filter(|u| u.starts_with("spotify:track:") && u.len() > "spotify:track:".len())
                .collect();
            actions::like_tracks(&api, &uris).await?;
            Ok(json!({}))
        }
        ("DELETE", "/me/tracks") => {
            let ids = query_param(query, "ids").unwrap_or_default();
            let uris: Vec<String> = ids
                .split(',')
                .map(track_uri)
                .filter(|u| u.starts_with("spotify:track:") && u.len() > "spotify:track:".len())
                .collect();
            actions::unlike_tracks(&api, &uris).await?;
            Ok(json!({}))
        }
        ("POST", "/me/playlists") => {
            let v: Value = serde_json::from_str(body).map_err(|_| bad_request("Invalid playlist details."))?;
            let name = v.get("name").and_then(Value::as_str).unwrap_or("").trim();
            if name.is_empty() || name.chars().count() > 100 {
                return Err(bad_request("Enter a playlist name (1 to 100 characters)."));
            }
            let desc: String = v
                .get("description")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .chars()
                .take(300)
                .collect();
            let Some(user) = viewer else {
                return Err(SpotifyError::Status { status: 401, body: "Sign in with Spotify first.".into() });
            };
            let uri = actions::create_playlist(&api, user, name, actions::RootlistPosition::Bottom).await?;
            if !desc.is_empty() {
                actions::update_playlist_metadata(
                    &api,
                    &uri,
                    actions::PlaylistMetadataUpdate {
                        name: None,
                        description: Some(&desc),
                        clear_description: false,
                    },
                )
                .await?;
            }
            Ok(json!({
                "uri": uri,
                "id": id_from_uri(&uri, "spotify:playlist:"),
                "name": name,
                "description": desc,
            }))
        }
        ("POST", r) if r.starts_with("/playlists/") && r.ends_with("/tracks") => {
            let id = playlist_id_for(route, "/tracks").ok_or_else(|| bad_request("Invalid playlist."))?;
            let playlist_uri = format!("spotify:playlist:{id}");
            let v: Value = serde_json::from_str(body).map_err(|_| bad_request("Pick a song to add."))?;
            let mut uris: Vec<String> = Vec::new();
            if let Some(uri) = v.get("uri").and_then(Value::as_str) {
                uris.push(track_uri(uri));
            }
            if let Some(list) = v.get("uris").and_then(Value::as_array) {
                for item in list.iter().take(100) {
                    if let Some(uri) = item.as_str() {
                        uris.push(track_uri(uri));
                    }
                }
            }
            uris.retain(|u| valid_spotify_track_uri(u));
            uris.dedup();
            if uris.is_empty() {
                return Err(bad_request("Pick a song to add."));
            }
            actions::add_to_playlist(&api, &playlist_uri, &uris, actions::PlaylistPosition::Bottom, None).await?;
            Ok(json!({ "added": uris.len() }))
        }
        ("DELETE", r) if r.starts_with("/playlists/") && r.ends_with("/tracks") => {
            let id = playlist_id_for(route, "/tracks").ok_or_else(|| bad_request("Invalid playlist."))?;
            let playlist_uri = format!("spotify:playlist:{id}");
            let uid = query_param(query, "uid").unwrap_or_default();
            if valid_uid(&uid) {
                actions::remove_from_playlist(&api, &playlist_uri, &[uid]).await?;
                return Ok(json!({ "removed": 1 }));
            }
            let target = query_param(query, "uri").map(|u| track_uri(&u)).unwrap_or_default();
            if !valid_spotify_track_uri(&target) {
                return Err(bad_request("Pick a song to remove."));
            }
            let removed = actions::remove_track_from_playlist(&api, &playlist_uri, &target).await?;
            Ok(json!({ "removed": removed }))
        }
        ("PUT", r) if r.starts_with("/playlists/") && r.ends_with("/tracks/reorder") => {
            let id = playlist_id_for(route, "/tracks/reorder").ok_or_else(|| bad_request("Invalid playlist."))?;
            let playlist_uri = format!("spotify:playlist:{id}");
            let v: Value = serde_json::from_str(body).map_err(|_| bad_request("Invalid playlist order."))?;
            let uid = v.get("uid").and_then(Value::as_str).unwrap_or("");
            if !valid_uid(uid) {
                let to = v.get("to").and_then(Value::as_u64).unwrap_or(0);
                return Err(bad_request(&format!("This song has no row id to move (target {to}).")));
            }
            let to = v.get("to").and_then(Value::as_u64).unwrap_or(0) as usize;
            let page = catalog::load_playlist_for(&sp, &api, &playlist_uri, viewer).await?;
            let Some(from) = page.uids.iter().position(|u| u == uid) else {
                return Err(bad_request("That song is no longer in this playlist. Refresh and try again."));
            };
            let len = page.uids.len();
            if len < 2 {
                return Ok(json!({ "moved": false }));
            }
            let to = to.min(len - 1);
            if from == to {
                return Ok(json!({ "moved": false }));
            }
            let mut remaining: Vec<String> = page.uids.iter().filter(|u| u.as_str() != uid).cloned().collect();
            let insert_at = to.min(remaining.len());
            let position = if insert_at == 0 {
                actions::PlaylistPosition::Top
            } else if insert_at >= remaining.len() {
                actions::PlaylistPosition::Bottom
            } else {
                actions::PlaylistPosition::BeforeUid(remaining[insert_at].clone())
            };
            remaining.clear();
            actions::move_playlist_items(&api, &playlist_uri, &[uid.to_string()], position).await?;
            Ok(json!({ "moved": true }))
        }
        _ => handle_detail(&pf, &sp, &api, viewer, route, limit).await,
    }
}

fn bad_request(msg: &str) -> SpotifyError {
    SpotifyError::Status { status: 400, body: msg.into() }
}

fn playlist_id_for<'a>(route: &'a str, suffix: &str) -> Option<&'a str> {
    let id = route.strip_prefix("/playlists/")?.strip_suffix(suffix)?;
    if id.is_empty() || id.len() > 64 {
        return None;
    }
    id.bytes()
        .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        .then_some(id)
}

fn valid_uid(uid: &str) -> bool {
    !uid.is_empty() && uid.len() <= 512 && uid.chars().all(|c| c.is_ascii_graphic() && c != '"' && c != '\\')
}

fn valid_spotify_track_uri(uri: &str) -> bool {
    let Some(rest) = uri.strip_prefix("spotify:track:") else { return false };
    !rest.is_empty() && uri.len() <= 96 && rest.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

async fn handle_detail(
    pf: &Pathfinder,
    sp: &SpClient,
    api: &ApiClient,
    viewer: Option<&str>,
    route: &str,
    limit: u64,
) -> Result<Value, SpotifyError> {
    if let Some(rest) = route.strip_prefix("/playlists/") {
        if rest.is_empty() || rest.contains('/') {
            return Err(not_found());
        }
        let uri = format!("spotify:playlist:{rest}");
        let page = catalog::load_playlist_for(sp, api, &uri, viewer).await?;
        return Ok(playlist_page_json(&page, limit as usize));
    }
    if let Some(rest) = route.strip_prefix("/albums/") {
        if rest.is_empty() || rest.contains('/') {
            return Err(not_found());
        }
        let uri = format!("spotify:album:{rest}");
        let page = catalog::load_album(pf, &uri).await?;
        return Ok(album_page_json(&page));
    }
    if let Some(rest) = route.strip_prefix("/artists/") {
        if rest.is_empty() {
            return Err(not_found());
        }
        let (id, tail) = match rest.split_once('/') {
            Some((id, tail)) => (id, Some(tail)),
            None => (rest, None),
        };
        let uri = format!("spotify:artist:{id}");
        let page = catalog::load_artist(pf, &uri).await?;
        return match tail {
            None => Ok(artist_page_json(&page)),
            Some("top-tracks") => Ok(json!({
                "tracks": page.top_tracks.iter().take(limit as usize).map(track_json).collect::<Vec<_>>()
            })),
            Some("albums") => Ok(json!({
                "items": artist_albums_json(&page).into_iter().take(limit as usize).collect::<Vec<_>>()
            })),
            Some(_) => Err(not_found()),
        };
    }
    Err(not_found())
}

fn not_found() -> SpotifyError {
    SpotifyError::Status { status: 404, body: "not found".into() }
}

/// Loads `libraryV3` pages only until `limit` entries of `kind` are found (or
/// the library ends). A large saved-album library no longer forces extra
/// pages before the Home playlist list can render.
async fn library_items(
    pf: &Pathfinder,
    viewer: Option<&str>,
    kind: LibraryKind,
    limit: usize,
) -> Result<Vec<LibraryItem>, SpotifyError> {
    let mut out = Vec::new();
    let mut offset = 0u64;
    let mut pages = 0usize;
    loop {
        let v = pf
            .web(
                "libraryV3",
                json!({
                    "filters": null,
                    "order": null,
                    "textFilter": null,
                    "features": ["LIKED_SONGS", "YOUR_EPISODES_V2", "PRERELEASES", "PRERELEASES_V2", "EVENTS"],
                    "limit": 100,
                    "offset": offset,
                    "flatten": false,
                    "expandedFolders": null,
                    "folderUri": null,
                    "includeFoldersWhenFlattening": true
                }),
            )
            .await?;
        let raw = v
            .pointer("/data/me/libraryV3/items")
            .and_then(Value::as_array)
            .map(|a| a.len())
            .unwrap_or(0);
        let total = v
            .pointer("/data/me/libraryV3/totalCount")
            .and_then(Value::as_u64)
            .unwrap_or(0);
        let page = catalog::parse_library_v3_page(&v, viewer);
        for item in page.items {
            if item.kind == kind {
                out.push(item);
                if out.len() >= limit {
                    break;
                }
            }
        }
        offset += raw as u64;
        pages += 1;
        if out.len() >= limit
            || raw == 0
            || pages >= MAX_LIBRARY_PAGES
            || (total > 0 && offset >= total)
            || offset >= 100_000
        {
            break;
        }
    }
    Ok(out)
}

/// Recently played songs, with full metadata (album, duration) resolved so
/// tapping a Home row gives a real duration, seek bar, queue row and lyrics
/// lookup. If a track cannot be resolved in time, the recent entry itself is used.
async fn recent_tracks_json(pf: &Pathfinder, limit: usize) -> Result<Vec<Value>, SpotifyError> {
    let mut picked: Vec<RecentItem> = Vec::new();
    let mut offset = 0u64;
    let mut pages = 0;
    while picked.len() < limit && pages < 2 {
        let page = catalog::load_recents(pf, offset, ((limit * 2) as u64).clamp(1, 50)).await?;
        let raw = page.items.len();
        let next = page.next_offset;
        for item in page.items {
            if item.kind == EntityKind::Track && item.uri.starts_with("spotify:track:") {
                picked.push(item);
                if picked.len() >= limit {
                    break;
                }
            }
        }
        pages += 1;
        if raw == 0 {
            break;
        }
        match next {
            Some(value) if value > offset => offset = value,
            _ => break,
        }
    }
    picked.truncate(limit);
    // Resolve album/duration one track at a time (cached getTrack) with a small
    // budget. No spawned tasks, no parallel burst, and a timeout keeps the
    // recent entry instead of failing the whole Home section.
    let mut by_uri: HashMap<String, Track> = HashMap::new();
    let deadline = tokio::time::Instant::now() + RECENT_META_BUDGET;
    for item in &picked {
        let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
        if remaining.is_zero() {
            break;
        }
        let wait = remaining.min(RECENT_META_TIMEOUT);
        if let Some(track) = enrich_recent_track(pf, &item.uri, wait).await {
            by_uri.insert(track.uri.clone(), track);
        }
    }
    Ok(picked
        .iter()
        .map(|item| match by_uri.get(&item.uri) {
            Some(track) => track_json(track),
            None => recent_track_json(item),
        })
        .collect())
}

async fn enrich_recent_track(pf: &Pathfinder, uri: &str, wait: Duration) -> Option<Track> {
    let v = tokio::time::timeout(wait, pf.get_track(uri)).await.ok()?.ok()?;
    let data = v.pointer("/data/trackUnion").unwrap_or(&v);
    let track = catalog::parse_track(data, uri);
    if track.title.is_empty() || track.title == "Unavailable track" {
        None
    } else {
        Some(track)
    }
}

async fn liked_tracks(
    pf: &Pathfinder,
    sp: &SpClient,
    api: &ApiClient,
    viewer: Option<&str>,
    limit: u64,
) -> Result<Vec<Track>, SpotifyError> {
    let query = json!({ "offset": 0, "limit": limit.min(500) });
    if let Ok(v) = pf.web("fetchLibraryTracks", query).await {
        if let Some(items) = v
            .pointer("/data/me/library/tracks/items")
            .and_then(Value::as_array)
        {
            let mut out = Vec::new();
            for it in items {
                let Some(data) = it.pointer("/track/data") else { continue };
                if data.get("__typename").and_then(Value::as_str) != Some("Track") {
                    continue;
                }
                let fallback = it
                    .pointer("/track/_uri")
                    .and_then(Value::as_str)
                    .unwrap_or("");
                let track = catalog::parse_track(data, fallback);
                out.push(track);
                if out.len() >= limit as usize {
                    break;
                }
            }
            return Ok(out);
        }
    }
    // Fallback: the spclient Liked Songs collection (loads every page).
    let page = catalog::load_liked_songs_for(sp, api, viewer).await?;
    Ok(page.tracks.into_iter().take(limit as usize).collect())
}

async fn top_tracks(pf: &Pathfinder, range: &str, limit: u64) -> Result<Vec<Track>, SpotifyError> {
    let v = pf
        .web(
            "userTopContent",
            json!({
                "includeTopArtists": false,
                "topArtistsInput": { "offset": 0, "limit": 0, "sortBy": "AFFINITY", "timeRange": range },
                "includeTopTracks": true,
                "topTracksInput": { "offset": 0, "limit": limit, "sortBy": "AFFINITY", "timeRange": range }
            }),
        )
        .await?;
    let items = [
        "/data/me/profile/topTracks/items",
        "/data/me/profile/topTracks",
        "/data/me/topTracks/items",
        "/data/me/topTracks",
    ]
    .iter()
    .find_map(|ptr| v.pointer(ptr).and_then(Value::as_array));
    let Some(items) = items else {
        // A missing section is not "no top tracks": report it so Home shows
        // its warning instead of silently dropping the section.
        return Err(SpotifyError::Status {
            status: 0,
            body: "top tracks returned no items".into(),
        });
    };
    let mut out = Vec::new();
    for item in items.iter().take(limit as usize) {
        let track_data = unwrap_top_track(item);
        let uri = track_data
            .get("uri")
            .or_else(|| track_data.get("_uri"))
            .and_then(Value::as_str)
            .unwrap_or("");
        if !uri.starts_with("spotify:track:") {
            continue;
        }
        let track = catalog::parse_track(track_data, uri);
        if track.title.is_empty() || track.title == "Unknown track" {
            continue;
        }
        out.push(track);
    }
    Ok(out)
}

// ---------------------------------------------------------------------------
// JSON mapping (Web API shapes that the Kotlin parsers already read)

fn image_url(art: &ImageSet) -> String {
    let raw = art
        .pick(640)
        .or_else(|| art.pick(300))
        .or_else(|| art.best_url())
        .unwrap_or_default();
    if raw.is_empty() {
        raw
    } else {
        catalog::image_url(&raw)
    }
}

fn images_json(art: &ImageSet) -> Value {
    let url = image_url(art);
    if url.is_empty() {
        json!([])
    } else {
        json!([{ "url": url, "width": 640, "height": 640 }])
    }
}

fn color_json(color: Option<u32>) -> Value {
    let hex = color_hex(color);
    if hex.is_empty() {
        Value::Null
    } else {
        json!(hex)
    }
}

fn track_json(track: &Track) -> Value {
    let id = id_from_uri(&track.uri, "spotify:track:");
    let artists: Vec<Value> = track
        .artists
        .iter()
        .map(|a| {
            json!({
                "id": id_from_uri(&a.uri, "spotify:artist:"),
                "uri": a.uri,
                "name": a.name,
            })
        })
        .collect();
    let mut artists = artists;
    if artists.is_empty() {
        let name = if track.artist_names.trim().is_empty() {
            "Unknown artist"
        } else {
            track.artist_names.trim()
        };
        artists.push(json!({ "id": "", "uri": "", "name": name }));
    }
    let (album_id, album_uri, album_name) = match track.album.as_ref() {
        Some(a) => (
            id_from_uri(&a.uri, "spotify:album:"),
            a.uri.clone(),
            a.name.clone(),
        ),
        None => (String::new(), String::new(), String::new()),
    };
    let mut o = json!({
        "type": "track",
        "id": id,
        "uri": track.uri,
        "name": track.title,
        "artists": artists,
        "album": {
            "id": album_id,
            "uri": album_uri,
            "name": album_name,
            "images": images_json(&track.art),
        },
        "duration_ms": track.duration_ms,
        "explicit": track.explicit,
    });
    if let Some(c) = track.color {
        o["color"] = color_json(Some(c));
    }
    o
}

fn recent_track_json(item: &RecentItem) -> Value {
    let id = id_from_uri(&item.uri, "spotify:track:");
    let mut artists: Vec<Value> = item
        .artists
        .iter()
        .map(|a| {
            json!({
                "id": id_from_uri(&a.uri, "spotify:artist:"),
                "uri": a.uri,
                "name": a.name,
            })
        })
        .collect();
    if artists.is_empty() {
        artists.push(json!({
            "id": "",
            "uri": "",
            "name": if item.subtitle.trim().is_empty() { "Unknown artist" } else { item.subtitle.trim() },
        }));
    }
    let mut o = json!({
        "type": "track",
        "id": id,
        "uri": item.uri,
        "name": item.title,
        "artists": artists,
        "album": { "id": "", "uri": "", "name": "", "images": images_json(&item.art) },
        "duration_ms": 0,
        "explicit": false,
    });
    if let Some(c) = item.color {
        o["color"] = color_json(Some(c));
    }
    o
}

fn playlist_page_json(page: &PlaylistPage, limit: usize) -> Value {
    let id = id_from_uri(&page.uri, "spotify:playlist:");
    let items: Vec<Value> = page
        .tracks
        .iter()
        .take(limit)
        .enumerate()
        .map(|(i, track)| {
            let mut o = track_json(track);
            if let Some(uid) = page.uids.get(i) {
                if !uid.is_empty() {
                    o["uid"] = json!(uid);
                }
            }
            o
        })
        .collect();
    json!({
        "type": "playlist",
        "id": id,
        "uri": page.uri,
        "name": page.title,
        "owner": { "display_name": page.owner },
        "images": images_json(&page.art),
        "description": page.description,
        "color": color_json(page.color),
        "tracks": {
            "total": page.total_tracks.max(page.tracks.len() as u64),
            "items": items,
        },
    })
}

fn album_page_json(page: &AlbumPage) -> Value {
    let id = id_from_uri(&page.uri, "spotify:album:");
    let artists: Vec<Value> = page
        .artists
        .iter()
        .map(|a| json!({ "id": id_from_uri(&a.uri, "spotify:artist:"), "uri": a.uri, "name": a.name }))
        .collect();
    json!({
        "type": "album",
        "id": id,
        "uri": page.uri,
        "name": page.title,
        "artists": if artists.is_empty() { vec![json!({"name": page.artist_names})] } else { artists },
        "images": images_json(&page.art),
        "release_date": page.year,
        "total_tracks": page.tracks.len(),
        "color": color_json(page.color),
        "tracks": { "items": page.tracks.iter().map(track_json).collect::<Vec<_>>() },
    })
}

fn artist_page_json(page: &ArtistPage) -> Value {
    let id = id_from_uri(&page.uri, "spotify:artist:");
    let art = if page.art.sources.is_empty() { &page.header_art } else { &page.art };
    let followers = page.followers.max(page.monthly_listeners);
    json!({
        "type": "artist",
        "id": id,
        "uri": page.uri,
        "name": page.name,
        "images": images_json(art),
        "followers": { "total": followers },
        "genres": [],
        "color": color_json(page.color),
    })
}

fn artist_albums_json(page: &ArtistPage) -> Vec<Value> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    // Kotlin asks for album and single groups only (include_groups=album,single).
    for card in page.albums.iter().chain(page.singles.iter()) {
        if !card.uri.starts_with("spotify:album:") || !seen.insert(card.uri.clone()) {
            continue;
        }
        let facts = page.releases.get(&card.uri);
        let release = facts
            .map(|f| {
                if !f.date.is_empty() {
                    f.date.clone()
                } else {
                    f.year.map(|y| y.to_string()).unwrap_or_default()
                }
            })
            .unwrap_or_default();
        out.push(json!({
            "type": "album",
            "id": id_from_uri(&card.uri, "spotify:album:"),
            "uri": card.uri,
            "name": card.title,
            "artists": [{ "name": page.name }],
            "images": images_json(&card.art),
            "release_date": release,
            "total_tracks": facts.and_then(|f| f.songs).unwrap_or(0),
            "color": color_json(card.color),
            }));
    }
    out
}

fn card_artist_json(card: &Card) -> Value {
    json!({
        "type": "artist",
        "id": id_from_uri(&card.uri, "spotify:artist:"),
        "uri": card.uri,
        "name": card.title,
        "images": images_json(&card.art),
        "followers": { "total": 0 },
        "genres": [],
        "color": color_json(card.color),
    })
}

fn card_album_json(card: &Card) -> Value {
    json!({
        "type": "album",
        "id": id_from_uri(&card.uri, "spotify:album:"),
        "uri": card.uri,
        "name": card.title,
        "artists": [{ "id": "", "uri": "", "name": if card.subtitle.is_empty() { "Unknown artist" } else { card.subtitle.as_str() } }],
        "images": images_json(&card.art),
        "release_date": "",
        "total_tracks": 0,
        "color": color_json(card.color),
    })
}

fn card_playlist_json(card: &Card) -> Value {
    json!({
        "type": "playlist",
        "id": id_from_uri(&card.uri, "spotify:playlist:"),
        "uri": card.uri,
        "name": card.title,
        "owner": { "display_name": if card.subtitle.is_empty() { "Spotify" } else { card.subtitle.as_str() } },
        "images": images_json(&card.art),
        "description": "",
        "tracks": { "total": 0 },
        "color": color_json(card.color),
    })
}

fn library_playlist_json(item: &LibraryItem) -> Value {
    json!({
        "type": "playlist",
        "id": id_from_uri(&item.uri, "spotify:playlist:"),
        "uri": item.uri,
        "name": item.name,
        "owner": { "display_name": if item.subtitle.is_empty() { "Spotify" } else { item.subtitle.as_str() } },
        "images": images_json(&item.art),
        "description": "",
        "tracks": { "total": item.count.unwrap_or(0) },
        "color": color_json(item.color),
    })
}

fn library_album_json(item: &LibraryItem) -> Value {
    json!({
        "type": "album",
        "id": id_from_uri(&item.uri, "spotify:album:"),
        "uri": item.uri,
        "name": item.name,
        "artists": [{ "id": "", "uri": "", "name": if item.subtitle.is_empty() { "Unknown artist" } else { item.subtitle.as_str() } }],
        "images": images_json(&item.art),
        "release_date": item.year.map(|y| y.to_string()).unwrap_or_default(),
        "total_tracks": 0,
        "color": color_json(item.color),
    })
}

fn library_artist_json(item: &LibraryItem) -> Value {
    json!({
        "type": "artist",
        "id": id_from_uri(&item.uri, "spotify:artist:"),
        "uri": item.uri,
        "name": item.name,
        "images": images_json(&item.art),
        "followers": { "total": 0 },
        "genres": [],
        "color": color_json(item.color),
    })
}

// ---------------------------------------------------------------------------
// Errors

fn fail(generation: u64, e: &SpotifyError) -> String {
    let raw_status = match e {
        SpotifyError::Status { status, .. } => *status,
        SpotifyError::MissingToken => 401,
        _ => 0,
    };
    // A proactive token refresh that Spotify rejects (invalid_grant) arrives
    // as a 400 with a `token refresh failed` body; that is an expired session
    // too. Any other 400/403 from a restricted item stays retryable and must
    // not sign the listener out.
    let refresh_rejected = match e {
        SpotifyError::Status { status, body } => {
            matches!(*status, 400 | 401 | 403) && body.contains("token refresh failed")
        }
        _ => false,
    };
    if raw_status == 401 || matches!(e, SpotifyError::MissingToken) || refresh_rejected {
        crate::engine::drop_session_generation(generation);
        return json!({ "ok": false, "status": 401, "error": "Spotify session expired. Sign in again." }).to_string();
    }
    if raw_status == 403 {
        return json!({ "ok": false, "status": 403, "error": "Spotify refused this request for your account." }).to_string();
    }
    let text = e.to_string();
    if raw_status == 429 || text.contains("rate-limited") || text.contains("rate limit") {
        let wait = crate::retry_after_secs(&text).unwrap_or(60).clamp(1, 300);
        return json!({
            "ok": false,
            "status": 429,
            "error": crate::rate_limit_message(Some(wait)),
            "retryAfter": wait.to_string(),
        })
        .to_string();
    }
    if raw_status == 404 {
        return json!({ "ok": false, "status": 404, "error": "Spotify could not find this item." }).to_string();
    }
    if raw_status == 400 {
        let msg = match e {
            SpotifyError::Status { body, .. } if !body.trim().is_empty() => body.trim(),
            _ => "Spotify could not do that right now. Try again.",
        };
        return json!({ "ok": false, "status": 400, "error": msg }).to_string();
    }
    // GraphQL errors and empty pages arrive as `Status { status: 200 }`; report
    // them as transient failures instead of a fake HTTP 200 error.
    let status = if raw_status == 200 { 0 } else { raw_status };
    if status == 0 {
        let error = if text.contains("timed out") || text.contains("timeout") || text.contains("connect") || text.starts_with("http error") || text.starts_with("io error") {
            "Couldn't reach Spotify. Check your connection and tap Retry."
        } else {
            "Spotify could not load this right now. Tap Retry."
        };
        return json!({ "ok": false, "status": 0, "error": error }).to_string();
    }
    json!({ "ok": false, "status": status, "error": "Spotify could not load this right now. Tap Retry." }).to_string()
}
