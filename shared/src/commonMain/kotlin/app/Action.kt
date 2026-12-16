package com.helloluckyhuang.mytextediter.app

internal enum class Action(val label: String) {
    New("新建"), Open("打开"), Save("保存"), SaveAs("另存为"), Find("查找"),
    Smaller("缩小"), Larger("放大"), Settings("设置")
}
