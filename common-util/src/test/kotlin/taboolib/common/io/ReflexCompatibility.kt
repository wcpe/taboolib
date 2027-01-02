package taboolib.common.io

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.tabooproject.reflex.ClassAnalyser
import org.tabooproject.reflex.ReflexClassMap
import taboolib.common.BinaryCache
import taboolib.common.PrimitiveSettings
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/** 独立进程只替换运行时的两个主包，保持框架、输入和类名不变。 */
object ReflexCompatibility {
    private val order = listOf("taboolib.fixture.Zulu", "taboolib.fixture.Alpha")

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size == 4) {
            scan(File(args[0]), File(args[1]), args[2].toBooleanStrict(), args[3].toBooleanStrict())
            return
        }
        val work = Files.createTempDirectory(File(args[0]).toPath(), "scan-").toFile()
        val jar = work.resolve("fixture.jar")
        fixture(jar)
        val original = System.getProperty("java.class.path").split(File.pathSeparator)
        val old = listOf(ClassAnalyser::class.java, ReflexClassMap::class.java).map {
            File(it.protectionDomain.codeSource.location.toURI()).canonicalFile
        }
        check(old.distinct().size == 2 && old.all { it.isFile })
        val replacements = args.drop(1).map { File(it).canonicalFile }
        check(replacements.all { it.isFile })
        val alternate = replacements + original.map { File(it).canonicalFile }.filterNot { it in old }
        fun run(dir: String, candidate: Boolean, warm: Boolean) {
            val cp = if (candidate) alternate.joinToString(File.pathSeparator) else original.joinToString(File.pathSeparator)
            val command = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path, "-cp", cp, javaClass.name,
                work.resolve(dir).path, jar.path, candidate.toString(), warm.toString()
            ).inheritIO().start()
            try {
                check(command.waitFor(90, TimeUnit.SECONDS) && command.exitValue() == 0) {
                    "扫描失败，目录 $dir，候选 $candidate，热读 $warm"
                }
            } finally {
                if (command.isAlive) command.destroyForcibly().waitFor()
            }
        }
        run("upgrade", false, false)
        run("upgrade", true, false)
        run("upgrade", true, true)
        run("upgrade", false, true)
        for (dir in listOf("a", "b")) run(dir, true, false)
        for (suffix in listOf("manifest", "cache", "inject")) {
            fun file(dir: String) = work.resolve("$dir/binary/${BinaryCache.SCAN_GENERATION}")
                .listFiles()!!.single { it.extension == suffix }
            val a = file("a")
            val b = file("b")
            check(a.name == b.name && a.readBytes().contentEquals(b.readBytes())) { "跨进程输出不一致 $suffix" }
        }
        work.deleteRecursively()
    }

    private fun scan(root: File, jar: File, candidate: Boolean, warm: Boolean) {
        val type = ReflexClassMap::class.java
        val writer = type.methods.singleOrNull { it.name == "serializeDeterministicToBytes" }
        check((writer != null) == candidate && type.methods.any { it.name == "prepareFileIndex" } == candidate)
        val digest = requireNotNull(ScanCache.fingerprint(jar))
        val identity = listOf(BinaryCache.SCAN_GENERATION, digest, "inject-v1", taboolibPath,
            PrimitiveSettings.TABOOLIB_VERSION, type.name, ReflexClassMap.VERSION, candidate, ScanCache.runtimeVersion)
        val key = MessageDigest.getInstance("SHA-256").digest(identity.joinToString("\u0000").toByteArray())
            .joinToString("") { "%02x".format(it) }
        val directory = root.resolve("binary/${BinaryCache.SCAN_GENERATION}")
        val manifest = directory.resolve("$key.manifest")
        check(manifest.exists() == warm)
        val finder = ClassAnalyser.ClassFinder { null }
        var hashes = 0
        val result = scanJar(jar, finder, root) { hashes++; ScanCache.fingerprint(it) }
        check(hashes == (if (warm) 1 else 2) && manifest.isFile)
        check(result.classes.keys.toList() == order && result.inject == order.toSet())
        val cache = requireNotNull(ScanCache.open(digest, root))
        val view = requireNotNull(cache.read(finder))
        check(view.classes.values.map { it.name } == order)
        check(view.classes.getValue(order.first()) !== result.classes.getValue(order.first()))
        val bytes = if (writer != null) writer.invoke(ReflexClassMap, result.classes) as ByteArray
            else ReflexClassMap.serializeToBytes(result.classes.toSortedMap())
        val table = manifest.inputStream().buffered().let { java.io.DataInputStream(it) }.use {
            check(it.readUTF() == key)
            directory.resolve(it.readUTF().substringBefore(' ') + ".cache")
        }
        check(table.readBytes().contentEquals(bytes))
        check(ReflexClassMap.deserializeFromFile(table, finder).keys.toList() == order.sorted())
        println("候选=$candidate 热读=$warm 清单=$key 类表=${table.name}")
    }

    private fun fixture(jar: File) {
        JarOutputStream(jar.outputStream()).use { out ->
            for (name in order) {
                val path = name.replace('.', '/')
                val cls = ClassWriter(0)
                cls.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, path, null, "java/lang/Object", null)
                cls.visitAnnotation("Ltaboolib/common/Inject;", true).visitEnd()
                cls.visitAnnotation("Ltaboolib/fixture/Marker;", true).apply {
                    visit("z", "末")
                    visit("a", "首")
                    visitEnd()
                }
                cls.visitEnd()
                out.putNextEntry(JarEntry("$path.class").apply { time = 0 })
                out.write(cls.toByteArray())
                out.closeEntry()
            }
        }
    }
}
