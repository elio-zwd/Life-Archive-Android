package com.elio.lifearchive.core.backup

import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.StandardWatchEventKinds
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AtomicWriteTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun maximumUtf8NameCanBeWrittenAndReplacedWithoutLeavingTemporaryFiles() {
        val root = temp.newFolder()
        val file = File(root, "中".repeat(84) + ".md")
        assertEquals(255, file.name.toByteArray(Charsets.UTF_8).size)
        atomicWrite(file, "第一版😀".toByteArray())
        atomicWrite(file, "第二版原文".toByteArray())
        assertEquals("第二版原文", file.readText())
        assertEquals(listOf(file.name), root.listFiles()!!.map { it.name })
    }

    @Test fun actualTemporaryFileNamesStayWithinTheByteLimitEvenOnWindows() {
        val root = temp.newFolder()
        FileSystems.getDefault().newWatchService().use { watcher ->
            root.toPath().register(watcher, StandardWatchEventKinds.ENTRY_CREATE)
            atomicWrite(File(root, "中".repeat(84) + ".md"), "边界正文".toByteArray())
            val key = requireNotNull(watcher.poll(5, TimeUnit.SECONDS)) { "未收到实际临时文件创建事件" }
            val names = key.pollEvents().map { it.context().toString() }.filter { it.endsWith(".pending") }
            assertTrue("必须核对实际创建的临时名称", names.isNotEmpty())
            names.forEach { assertTrue(it, it.toByteArray(Charsets.UTF_8).size <= 255) }
        }
    }

    @Test fun preexistingUserFileWithTheOldTemporaryNameIsNeverOverwrittenOrMoved() {
        val root = temp.newFolder()
        val target = File(root, "正文.md")
        val userFile = File(root, ".正文.md.pending").apply { writeText("用户原有内容") }
        atomicWrite(target, "新正文".toByteArray())
        assertEquals("新正文", target.readText())
        assertEquals("用户原有内容", userFile.readText())
        assertEquals(setOf(target.name, userFile.name), root.listFiles()!!.map { it.name }.toSet())
    }

    @Test fun failedReplacementKeepsTheOldTargetAndCanBeFollowedByAnotherWrite() {
        val root = temp.newFolder()
        val directory = File(root, "目标.md").apply { mkdirs() }
        val original = File(directory, "既有.md").apply { writeText("旧数据") }
        assertThrows(IOException::class.java) { atomicWrite(directory, "不能覆盖目录".toByteArray()) }
        assertEquals("旧数据", original.readText())
        val another = File(root, "重试.md")
        atomicWrite(another, "成功".toByteArray())
        assertEquals("成功", another.readText())
        assertTrue(root.listFiles()!!.none { it.name.startsWith(".atomic-") })
    }
}
