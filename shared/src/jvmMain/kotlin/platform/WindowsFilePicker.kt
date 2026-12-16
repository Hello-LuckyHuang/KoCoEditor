package com.helloluckyhuang.mytextediter.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil.memUTF8
import org.lwjgl.util.nfd.NFDOpenDialogArgs
import org.lwjgl.util.nfd.NFDPickFolderArgs
import org.lwjgl.util.nfd.NFDSaveDialogArgs
import org.lwjgl.util.nfd.NFDWindowHandle
import org.lwjgl.util.nfd.NativeFileDialog.*
import java.nio.file.Files
import java.nio.file.Path

// Native File Dialog Extended uses the Windows shell's IFileOpenDialog / IFileSaveDialog.
// The owner HWND provides modality while Compose keeps processing window events.
internal suspend fun pickWindowsPath(
    owner: Long, start: Path?, folder: Boolean = false, saveName: String? = null
): Path? = withContext(Dispatchers.IO) {
    val directory = start?.takeIf { it.isAbsolute && Files.isDirectory(it) }
    // COM initialization, Show, result disposal and shutdown must stay on one thread.
    check(NFD_Init() == NFD_OKAY) { NFD_GetError() ?: "无法初始化 Windows 文件对话框" }
    try {
        MemoryStack.stackPush().use { stack ->
            val parent = NFDWindowHandle.calloc(stack)
                .type(NFD_WINDOW_HANDLE_TYPE_WINDOWS.toLong()).handle(owner)
            val initial = directory?.let { stack.UTF8(it.toString()) }
            val result = stack.callocPointer(1)
            val status = when {
                folder -> NFD_PickFolder_With(result, NFDPickFolderArgs.calloc(stack)
                    .parentWindow(parent).defaultPath(initial))
                saveName != null -> NFD_SaveDialog_With(result, NFDSaveDialogArgs.calloc(stack)
                    .parentWindow(parent).defaultPath(initial).defaultName(stack.UTF8(saveName)))
                else -> NFD_OpenDialog_With(result, NFDOpenDialogArgs.calloc(stack)
                    .parentWindow(parent).defaultPath(initial))
            }
            when (status) {
                NFD_CANCEL -> null
                NFD_OKAY -> {
                    val address = result[0]
                    try { Path.of(memUTF8(address)) } finally { NFD_FreePath(address) }
                }
                else -> error(NFD_GetError() ?: "Windows 文件对话框操作失败")
            }
        }
    } finally {
        NFD_Quit()
    }
}
