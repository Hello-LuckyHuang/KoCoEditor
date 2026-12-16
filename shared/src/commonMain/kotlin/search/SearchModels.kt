package com.helloluckyhuang.mytextediter.search

import com.helloluckyhuang.mytextediter.editor.Span

internal data class SearchOptions(val regex: Boolean, val matchCase: Boolean, val wholeWord: Boolean) {
    val plain get() = !regex && matchCase && !wholeWord
}

internal enum class SearchAction { Next, Previous, SelectAll, Replace, ReplaceAll }
internal data class SearchResult(val spans: List<Span>, val count: Int, val replacement: String? = null)
