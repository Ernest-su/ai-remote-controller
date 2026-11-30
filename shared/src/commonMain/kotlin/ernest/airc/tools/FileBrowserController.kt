package ernest.airc

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

interface FileBrowserTarget {
    fun checkCurrent()
    suspend fun request(tool: String, args: JsonObject): String
}

fun interface FileBrowserConnection {
    fun fileBrowserTarget(): FileBrowserTarget
}

class FileBrowserController(
    private val scope: CoroutineScope,
    private val connection: FileBrowserConnection? = null,
    private val request: suspend (String, JsonObject) -> String,
) {
    fun createDirectory(name:String,available:Boolean) {
        if(!available || state.value.loading || state.value.readOnly || !validTargetFileName(name))return
        val token=generation;val root=state.value.root;val parent=state.value.path
        val path=listOf(parent,name).filter{it.isNotEmpty()}.joinToString("/")
        mutable.update{it.copy(loading=true,error=null)}
        launchOperation {
            try {
                val target = listedTarget ?: connection?.fileBrowserTarget()
                val args=buildJsonObject{put("root",root);put("path",path)}
                val payload=if(connection!=null)checkNotNull(target).request("files.mkdir",args)else request("files.mkdir",args)
                if(connection!=null)checkNotNull(target).checkCurrent()
                val result=json.parseToJsonElement(payload).jsonObject
                check(result["root"]?.jsonPrimitive?.content==root && result["path"]?.jsonPrimitive?.content==path && result["created"]?.jsonPrimitive?.boolean==true){"目录创建响应不匹配"}
                if(token==generation){mutable.update{it.copy(loading=false)};load(parent,available)}
            }catch(e:CancellationException){if(token==generation)mutable.update{it.copy(loading=false)};throw e}
            catch(e:Exception){if(token==generation)mutable.update{it.copy(loading=false,error=e.message ?: "创建目录失败")}}
        }
    }
    fun rename(entry: TargetFileEntry, name: String, available: Boolean) {
        if (!available || state.value.loading || state.value.readOnly || !validTargetFileName(entry.name) || !validTargetFileName(name) || name == entry.name || entry.kind !in listOf("file", "directory", "symlink") || state.value.entries.none { it == entry }) return
        val token = generation; val root = state.value.root; val parent = state.value.path
        val path = listOf(parent, entry.name).filter { it.isNotEmpty() }.joinToString("/")
        val destination = listOf(parent, name).filter { it.isNotEmpty() }.joinToString("/")
        val owner = listedTarget
        if (connection != null) try { checkNotNull(owner) { "请先刷新当前设备目录" }.checkCurrent() }
            catch (e: Exception) { mutable.update { it.copy(error = e.message ?: "目标连接已改变") }; return }
        mutable.update { it.copy(loading = true, error = null) }
        launchOperation {
            try {
                val arguments = buildJsonObject { put("root", root); put("path", path); put("name", name) }
                val response = if (connection != null) checkNotNull(owner).request("files.rename", arguments) else request("files.rename", arguments)
                if (connection != null) checkNotNull(owner).checkCurrent()
                val result = json.parseToJsonElement(response).jsonObject
                check(result["root"]?.jsonPrimitive?.content == root && result["path"]?.jsonPrimitive?.content == path && result["destination"]?.jsonPrimitive?.content == destination && result["renamed"]?.jsonPrimitive?.boolean == true) { "重命名响应与目标不匹配" }
                if (token == generation) { mutable.update { it.copy(loading = false) }; load(parent, available) }
            } catch (e: CancellationException) { if (token == generation) mutable.update { it.copy(loading = false) }; throw e }
            catch (e: Exception) { if (token == generation) mutable.update { it.copy(loading = false, error = e.message ?: "重命名失败") } }
        }
    }
    private suspend fun query(tool:String,args:JsonObject):String {
        if(connection==null)return request(tool,args)
        val target = listedTarget ?: connection.fileBrowserTarget()
        val result=target.request(tool,args)
        target.checkCurrent()
        return result
    }
    private val mutable = MutableStateFlow(FileBrowserState())
    val state = mutable.asStateFlow()
    private val json = Json { ignoreUnknownKeys = true }
    private var listedTarget: FileBrowserTarget? = null
    private var generation = 0L
    private var job: Job? = null
    private fun launchOperation(action:suspend CoroutineScope.()->Unit) {
        val next=scope.launch(start=CoroutineStart.LAZY,block=action)
        job=next
        next.start()
    }
    fun clear() { listedTarget = null; generation++; job?.cancel(); job = null; mutable.value = FileBrowserState() }
    fun selectRoot(root: String) {
        if (root !in listOf("downloads","inbox","full") || state.value.loading || root == state.value.root) return
        clear(); mutable.value = FileBrowserState(root = root)
    }
    /** Breadcrumbs may only navigate to an ancestor inside the current root. */
    fun ancestor(path: String, available: Boolean) {
        val current = state.value.path
        if (path == current || (path.isNotEmpty() && !current.startsWith("$path/"))) return
        if (path.isNotEmpty() && path.split('/').any { !validTargetFileName(it) }) return
        load(path, available)
    }
    fun refresh(available: Boolean) = load(state.value.path, available)
    fun parent(available: Boolean) { if (state.value.path.isNotEmpty()) load(state.value.path.substringBeforeLast('/', ""), available) }
    fun enter(entry: TargetFileEntry, available: Boolean) {
        if (entry.kind != "directory" || !validTargetFileName(entry.name)) return
        val path = listOf(state.value.path, entry.name).filter { it.isNotEmpty() }.joinToString("/")
        load(path, available)
    }
    fun more(available: Boolean) { if (state.value.nextCursor != null) load(state.value.path, available, true) }
    private fun compareNames(left:String,right:String):Int {
        val a=left.encodeToByteArray();val b=right.encodeToByteArray()
        for(index in 0 until minOf(a.size,b.size)) {
            val order=(a[index].toInt() and 255).compareTo(b[index].toInt() and 255)
            if(order!=0)return order
        }
        return a.size.compareTo(b.size)
    }
    private fun load(path: String, available: Boolean, append: Boolean = false) {
        if (!available || state.value.loading) return
        val cursor = if (append) state.value.nextCursor else null
        val token = generation
        val root = state.value.root
        mutable.update { it.copy(loading = true, error = null, selected = null) }
        launchOperation {
            try {
                val destination = if (append) listedTarget else connection?.fileBrowserTarget()
                val arguments = buildJsonObject { put("root",root); put("path", path); put("limit", 50); cursor?.let { put("cursor", it) } }
                val response = if (connection != null) checkNotNull(destination).request("files.list", arguments) else request("files.list", arguments)
                if (connection != null) checkNotNull(destination).checkCurrent()
                val page = json.decodeFromString<TargetFilesPage>(response)
                check(page.root == root && page.path == path && page.entries.size <= 50) { "文件列表响应与请求不匹配" }
                check(page.entries.all { entry ->
                    validTargetFileName(entry.name) && entry.kind in listOf("file", "directory", "symlink", "other") &&
                        (entry.sizeBytes?.let { it >= 0 } ?: true) &&
                        (entry.linkError == null || entry.isSymbolicLink && entry.kind == "symlink") &&
                        (entry.targetName?.let { entry.isSymbolicLink && validTargetFileName(it) } ?: true) &&
                        (entry.linkTarget?.let { target -> entry.isSymbolicLink && target.length <= 4096 && target.none { it.isISOControl() } } ?: true)
                } && page.entries.map { it.name }.distinct().size == page.entries.size) { "文件列表条目无效" }
                check(page.entries.zipWithNext().all { (a,b) -> compareNames(a.name,b.name)<0 } &&
                    (cursor==null || page.entries.all { compareNames(it.name,cursor)>0 })) { "目录分页顺序无效，请刷新目录" }
                val nextCursor = page.nextCursor
                check(nextCursor == null || (validTargetFileName(nextCursor) && nextCursor != cursor && nextCursor == page.entries.lastOrNull()?.name)) { "无效分页游标" }
                if (token == generation) mutable.update {
                    listedTarget = destination
                    val entries = if (append) (it.entries + page.entries) else page.entries
                    check(entries.size <= 4096) { "目录缓存超过 4096 项，请选择更小目录" }
                    FileBrowserState(path, entries, page.nextCursor, loaded = true, root = root, contentRevision = it.contentRevision + if(append) 0 else 1, readOnly = page.readOnly)
                }
            } catch (e: CancellationException) {
                if (token == generation) mutable.update { it.copy(loading = false) }
                throw e
            }
            catch (e: Exception) { if (token == generation) mutable.update { it.copy(loading = false, error = e.message ?: "读取目录失败") } }
        }
    }
    fun inspect(entry: TargetFileEntry, available: Boolean) {
        if (!available || state.value.loading || entry.kind !in listOf("file", "directory", "symlink") || !validTargetFileName(entry.name)) return
        val path = listOf(state.value.path, entry.name).filter { it.isNotEmpty() }.joinToString("/")
        val token = generation
        val root = state.value.root
        mutable.update { it.copy(loading = true, error = null, selected = null) }
        launchOperation {
            try {
                val result = json.decodeFromString<TargetFileStat>(query("files.stat", buildJsonObject { put("root",root); put("path", path) }))
                check(result.root == root && result.path == path && result.kind in listOf("file", "directory", "symlink") && (entry.isSymbolicLink || result.kind == entry.kind) &&
                    (result.sizeBytes?.let { it >= 0 } ?: true)) { "文件属性响应与请求不匹配" }
                if (token == generation) mutable.update { it.copy(loading = false, selected = result) }
            } catch (e: CancellationException) {
                if (token == generation) mutable.update { it.copy(loading = false) }
                throw e
            }
            catch (e: Exception) { if (token == generation) mutable.update { it.copy(loading = false, error = e.message ?: "读取属性失败") } }
        }
    }
}
