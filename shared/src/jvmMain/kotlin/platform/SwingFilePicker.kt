package com.helloluckyhuang.mytextediter.platform

import com.formdev.flatlaf.FlatLightLaf
import kotlinx.coroutines.suspendCancellableCoroutine
import java.awt.Window
import java.io.File
import java.nio.file.Path
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.UIManager

// Initialize Swing styling only when a picker is requested. Queue the modal
// event loop outside Compose's recomposition and frame callbacks.
internal suspend fun pickSwingPath(
    owner: Window, start: Path?, folder: Boolean, saveName: String?
): Path? = suspendCancellableCoroutine { continuation ->
    SwingUtilities.invokeLater {
        if (!continuation.isActive) return@invokeLater
        continuation.resumeWith(runCatching {
            if (UIManager.getLookAndFeel() !is FlatLightLaf) {
                check(FlatLightLaf.setup()) { "无法初始化 FlatLaf" }
                UIManager.put("Button.arc", 8)
                UIManager.put("Component.arc", 8)
                UIManager.put("TextComponent.arc", 8)
            }
            val chooser = EditorFileChooser(start?.toFile()?.takeIf { it.isDirectory }, folder, saveName)
            continuation.invokeOnCancellation { SwingUtilities.invokeLater { chooser.cancelSelection() } }
            val result = if (saveName != null) chooser.showSaveDialog(owner) else chooser.showOpenDialog(owner)
            when (result) {
                JFileChooser.APPROVE_OPTION -> chooser.selectedFile.toPath().toAbsolutePath().normalize()
                JFileChooser.CANCEL_OPTION -> null
                else -> error("无法完成文件选择")
            }
        })
    }
}

private class EditorFileChooser(start: File?, private val folder: Boolean, saveName: String?) : JFileChooser(start) {
    init {
        fileSelectionMode = if (folder) DIRECTORIES_ONLY else FILES_ONLY
        dialogTitle = when {
            folder -> "选择文件夹"
            saveName != null -> "另存为"
            else -> "打开文件"
        }
        if (folder) approveButtonText = "选择文件夹"
        if (saveName != null) selectedFile = File(currentDirectory, saveName)
    }

    override fun approveSelection() {
        val file = selectedFile ?: return
        if (!folder && file.isDirectory) {
            currentDirectory = file
            return
        }
        val error = when {
            folder && !file.isDirectory -> "请选择现有文件夹"
            dialogType == SAVE_DIALOG && file.absoluteFile.parentFile?.isDirectory != true -> "保存目录不存在"
            dialogType == OPEN_DIALOG && !folder && !file.isFile -> "请选择现有文件"
            else -> null
        }
        if (error != null) {
            JOptionPane.showMessageDialog(this, error, dialogTitle, JOptionPane.WARNING_MESSAGE)
            return
        }
        if (dialogType == SAVE_DIALOG && file.exists()) {
            val options = arrayOf("覆盖", "取消")
            val answer = JOptionPane.showOptionDialog(this, "文件“${file.name}”已存在，是否覆盖？",
                "确认另存为", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options.last())
            if (answer != 0) return
        }
        super.approveSelection()
    }
}
