fn main() {
    println!("cargo:rerun-if-changed=cpp");

    let mut build = cc::Build::new();
    build
        .cpp(true)
        .std("c++17")
        .file("cpp/imgproc.cpp")
        .include("cpp")
        .warnings(true)
        .flag_if_supported("-fno-exceptions")
        .flag_if_supported("-fno-rtti")
        .flag_if_supported("-fvisibility=hidden")
        // The kernels use only header-only templates and libc, so no C++
        // runtime has to be linked or shipped (no libc++_shared.so in the APK).
        .cpp_link_stdlib(None);

    build.compile("noctra_imgproc");
}
