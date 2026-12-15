// Корневой build-скрипт: только объявление версий плагинов.
buildscript {
    repositories {
        mavenCentral()
    }
    dependencies {
        // AGP 9.5 поставляет built-in Kotlin 2.2.10, чей KGP ещё вызывает
        // Configuration.setVisible() (deprecated в Gradle 9.9). KGP 2.4.21
        // совместим с AGP 9.5/Gradle 9.9 и убирает это предупреждение.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    // AGP 9 компилирует Kotlin сам (built-in Kotlin); отдельный
    // org.jetbrains.kotlin.android больше не применяется. Compose-компилятор
    // должен совпадать с версией Kotlin (2.4.21).
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
