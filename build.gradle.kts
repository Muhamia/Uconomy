// 根构建脚本：只声明插件，不在此处 apply，各模块按需启用。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.ksp) apply false
}
