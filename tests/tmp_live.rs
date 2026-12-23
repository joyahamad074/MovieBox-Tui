#[tokio::test]
async fn the_challenge_opens() {
    let c = moviebox_tui::providers::dramachi::DramachiClient::new();
    let d = c.details("57431").await.expect("details");
    println!("RESULT {} seasons {:?}", d.title, d.seasons.iter().map(|s| (s.number, s.episodes.len())).collect::<Vec<_>>());
    let s = c.episode_streams("57431", 1, 1).await.expect("streams");
    println!("RESULT streams {} {:?}", s.len(), s.first().map(|r| r.filename.clone()));
    assert!(!s.is_empty());
}
