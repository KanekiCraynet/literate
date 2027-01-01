use std::time::Instant;
fn main() {
    let mut html = String::new();
    for i in 0..2000 {
        html.push_str(&format!("<p>Chapter {i} &amp; the <b>quick</b> brown fox&nbsp;jumps over the lazy dog. &quot;Again,&quot; she said &#8212; twice.</p>"));
        if i % 50 == 0 { html.push_str("<p><img src=\"https://example.com/img.jpg\"></p>"); }
    }
    println!("input {} bytes", html.len());
    let out = literate_html::html_paragraphs(&html);
    println!("output {} bytes", out.len());
    let start = Instant::now();
    let mut total = 0usize;
    for _ in 0..20 { total += literate_html::html_paragraphs(&html).len(); }
    println!("rust html_paragraphs x20: {:?} (total {})", start.elapsed(), total);
    // Image-free chapter: the next-image scan must stay linear.
    let plain = "<p>Chapter text without any illustration at all here.</p>".repeat(2000);
    let start = Instant::now();
    let mut total = 0usize;
    for _ in 0..20 { total += literate_html::html_paragraphs(&plain).len(); }
    println!("rust image-free x20: {:?} (total {})", start.elapsed(), total);
}
