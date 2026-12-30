fn main() {
    let dir = std::env::var("ET_LIBRARIES").expect("build with scripts/native.py");
    println!("cargo:rerun-if-env-changed=ET_LIBRARIES");
    println!("cargo:rustc-link-search=native={dir}");
    println!("cargo:rustc-link-lib=dylib=hev-socks5-tunnel");
}
