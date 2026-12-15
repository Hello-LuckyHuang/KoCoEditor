package com.helloluckyhuang.mytextediter

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
