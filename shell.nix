# Development shell for Nix users (`nix-shell`), mainly for NixOS, where the prebuilt SDK binaries Gradle and the
# SDK manager download (aapt2, aidl, emulator) don't run.
#
# - JDK 21 (matches mise.toml)
# - Android SDK composed by nixpkgs androidenv (read-only store SDK): platforms for targetSdk/compileSdk and the
#   build-tools AGP uses, see ProjectConfig.Android
# - A separate SDK with the emulator and an x86_64 system image for instrumented tests
let
  # pinned for reproducible SDK store paths; update the rev and hash together (`nix-prefetch-url --unpack <url>`)
  nixpkgs = builtins.fetchTarball {
    url = "https://github.com/NixOS/nixpkgs/archive/04906337b6d53e8bb0eaf0470ae9f070a4d4eb55.tar.gz";
    sha256 = "1ixmpdkxv55py03w9gj4qn4p90jn494a5zzx3j90c703gaa3dhcl";
  };
  pkgs = import nixpkgs {
    config = {
      allowUnfree = true;
      android_sdk.accept_license = true;
    };
  };
  buildToolsVersion = "36.0.0";
  android = pkgs.androidenv.composeAndroidPackages {
    platformVersions = [ "36" "37.0" ];
    buildToolsVersions = [ buildToolsVersion ];
  };
  # system images are installed for every platform of a composition, so the emulator gets its own SDK
  emulatorAndroid = pkgs.androidenv.composeAndroidPackages {
    platformVersions = [ "36.1" ];
    includeEmulator = true;
    includeSystemImages = true;
    systemImageTypes = [ "google_apis" ];
    abiVersions = [ "x86_64" ];
  };
  sdk = "${android.androidsdk}/libexec/android-sdk";
  emulatorSdk = "${emulatorAndroid.androidsdk}/libexec/android-sdk";
in
pkgs.mkShell {
  packages = [
    pkgs.jdk21
    android.androidsdk
  ];
  shellHook = ''
    # emulator and avdmanager from the emulator SDK, so avdmanager finds its system image
    export PATH="${emulatorAndroid.androidsdk}/bin:${emulatorSdk}/emulator:$PATH"
    # avdmanager defaults to XDG, the emulator to ~/.android
    export ANDROID_AVD_HOME="$HOME/.android/avd"
  '';
  JAVA_HOME = pkgs.jdk21.home;
  # both set to the same SDK, AGP fails if they point to different ones
  ANDROID_HOME = sdk;
  ANDROID_SDK_ROOT = sdk;
  # SDK with the emulator and system image, for creating and starting an AVD
  ANDROID_EMULATOR_SDK = emulatorSdk;
  # AGP downloads an aapt2 that can't run on NixOS, use the SDK's.
  # No Gradle daemon: it would keep the store paths of the shell that started it.
  GRADLE_OPTS = "-Dorg.gradle.daemon=false -Dorg.gradle.project.android.aapt2FromMavenOverride=${sdk}/build-tools/${buildToolsVersion}/aapt2";
}
