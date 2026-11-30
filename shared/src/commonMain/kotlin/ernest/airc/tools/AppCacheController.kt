package ernest.airc
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

interface AppCacheTarget {
    fun checkCurrent()
    suspend fun request(tool: String, arguments: JsonObject): String
    suspend fun approveCache(arguments: JsonObject): String
}

fun interface AppCacheConnection {
    fun appCacheTarget(): AppCacheTarget
}

class AppCacheController(private val scope: CoroutineScope, private val connection: AppCacheConnection) {
    private val mutable=MutableStateFlow(AppCacheState());val state=mutable.asStateFlow()
    private val json=Json{ignoreUnknownKeys=true}
    private var generation=0L;private var job:Job?=null;private var approval:CompletableDeferred<Boolean>?=null
    fun clear(){generation++;job?.cancel();mutable.value=AppCacheState()}
    fun confirm(accepted:Boolean){approval?.complete(accepted)}
    fun dismissPending() {
        val decision = approval
        if (decision != null) decision.complete(false)
        else if (state.value.busy && state.value.phase == "preparing") job?.cancel()
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun run(available:Boolean,operation:suspend(Long,AppCacheTarget)->Unit){
        if(!available||state.value.busy)return
        val token=generation;mutable.update{it.copy(busy=true,phase="preparing",error=null,message=null,noticeId=Uuid.random().toString())}
        job=scope.launch{try{operation(token,connection.appCacheTarget())}catch(e:CancellationException){throw e}catch(e:Exception){if(token==generation)mutable.update{it.copy(error=e.message ?: "应用操作失败")}}finally{if(token==generation)mutable.update{it.copy(busy=false,proposal=null)}}}
    }
    fun prepare(packageName:String,available:Boolean,onComplete:()->Unit={})=run(available){token,target->
        val proposal=json.decodeFromString<AppCacheProposal>(target.request("apps.clear_cache",buildJsonObject{put("package",packageName)}))
        check(proposal.app.packageName==packageName){"缓存清理确认对象不匹配"}
        executeProposal(proposal,token,target,onComplete)
    }
    fun pending(available:Boolean,onComplete:()->Unit={})=run(available){token,target->
        val proposals=json.decodeFromString<List<AppCacheProposal>>(target.request("apps.cache_pending",JsonObject(emptyMap())))
        executeProposal(proposals.firstOrNull() ?: error("没有待确认的缓存清理"),token,target,onComplete)
    }
    private suspend fun executeProposal(proposal:AppCacheProposal,token:Long,target:AppCacheTarget,onComplete:()->Unit){
        check(proposal.kind=="app_cache_clear"&&proposal.approvalRequired&&proposal.cacheOnly&&proposal.mode=="package_manager_cache_only"&&!proposal.app.system&&proposal.app.appId>=10000){"缓存清理提案无效"}
        target.checkCurrent();val pending=CompletableDeferred<Boolean>();approval=pending
        if(token==generation)mutable.update{it.copy(proposal=proposal,phase="awaiting_approval")}
        var submitted=false
        try{
            if(!pending.await())return
            target.checkCurrent();submitted=true
            if(token==generation)mutable.update{it.copy(proposal=null,phase="committing")}
            var task=json.decodeFromString<TransferProgress>(target.approveCache(buildJsonObject{put("id",proposal.id)}))
            val taskId=task.id
            while(true){
                check(task.id==taskId && task.direction=="app_cache_clear" && task.root=="apps" && task.name==proposal.app.packageName && task.unit=="items"){"缓存清理任务对象不匹配"}
                if(task.phase in listOf("completed","failed","cancelled"))break
                delay(300);target.checkCurrent()
                task=json.decodeFromString<TransferProgress>(target.request("task.progress",buildJsonObject{put("id",taskId)}))
            }
            check(task.phase=="completed"){task.error ?: "缓存清理未完成"}
            val result=checkNotNull(task.result).jsonObject
            check(result["package"]?.jsonPrimitive?.content==proposal.app.packageName && result["userId"]?.jsonPrimitive?.int==proposal.app.userId && result["cacheOnly"]?.jsonPrimitive?.boolean==true && result["completed"]?.jsonPrimitive?.boolean==true){"缓存清理结果对象不匹配"}
            if(token==generation){mutable.update{it.copy(phase="completed",message="系统已报告缓存清理完成：${proposal.app.packageName}（用户 ${proposal.app.userId}）。未测量释放空间，请核对目标状态。")};onComplete()}
        }finally{
            if(!submitted)withContext(NonCancellable){withTimeoutOrNull(5000){runCatching{target.checkCurrent();target.approveCache(buildJsonObject{put("id",proposal.id);put("accepted",false)})}}}
            if(approval===pending)approval=null
        }
    }
}
