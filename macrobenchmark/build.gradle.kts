plugins {
    id("com.android.library")
}

// 自己計測用のテスト APK。対象アプリと準備用 APK は別途インストールする。
android {
    namespace = "com.thinkcanvas.macrobenchmark"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        // API 33 以下の user build ではコンパイル状態のリセットで投入データが消える。
        minSdk = 34
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    androidTestImplementation("androidx.benchmark:benchmark-macro-junit4:1.5.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
