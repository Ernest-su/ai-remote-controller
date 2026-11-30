package ernest.airc
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

interface SystemActionTarget {
    fun checkCurrent()
    suspend fun request(tool: String, arguments: JsonObject): String
    suspend fun approveSystem(arguments: JsonObject): String
}

/** Serializes controller state for adapters whose callbacks span multiple dispatchers. */
interface SystemActionLock {
    fun <T> locked(block: () -> T): T
}

private object MainThreadSystemActionLock : SystemActionLock {
    override fun <T> locked(block: () -> T): T = block()
}

/** With the default lock, calls and the coroutine scope must stay on the UI dispatcher. */
class SystemActionController(
    private val scope: CoroutineScope,
    private val targetForAction: () -> SystemActionTarget,
    private val beforeSubmit: () -> Unit = {},
    private val lock: SystemActionLock = MainThreadSystemActionLock,
) {
    private val mutable=MutableStateFlow(SystemActionState());val state=mutable.asStateFlow()
    private val json=Json{ignoreUnknownKeys=true}
    private fun update(token:Long,change:(SystemActionState)->SystemActionState)=lock.locked{if(token==generation)mutable.update(change)}
    private var generation=0L;private var job:Job?=null;private var approval:CompletableDeferred<Boolean>?=null
    fun clear(){lock.locked{
        generation++;job?.cancel();approval=null
        mutable.update { previous ->
            if(previous.requiresVerification) SystemActionState(
                message="先前目标的系统操作可能已提交，请核对该设备实际状态；连接变化不能证明成功。",
                requiresVerification=true)
            else SystemActionState()
        }
    }
    }
    fun confirm(accepted:Boolean){lock.locked{approval?.complete(accepted)}}
    fun cancelPreparation() {
        lock.locked {
            if (!mutable.value.busy || mutable.value.requiresVerification) return@locked
            generation++
            job?.cancel()
            approval = null
            mutable.value = SystemActionState()
        }
    }
    fun prepare(action:String,available:Boolean)=run(available,action)
    fun pending(available:Boolean)=run(available,null)
    private fun run(available:Boolean,action:String?){lock.locked{
        if(!available||state.value.busy)return@locked
        val target=try{targetForAction()}catch(_:IllegalStateException){
            mutable.update{it.copy(error="请先连接设备，再准备系统操作。")}
            return@locked
        }
        val token=generation
        mutable.value=SystemActionState(busy=true)
        val task=scope.launch(start=CoroutineStart.LAZY){
            var proposal:SystemActionProposal?=null;var submitted=false
            try {
                val payload=target.request(if(action==null)"device.system_pending" else "device.system_action",buildJsonObject{action?.let{put("action",it)}})
                val p=if(action==null)json.decodeFromString<List<SystemActionProposal>>(payload).firstOrNull() ?: error("没有待确认的系统操作") else json.decodeFromString<SystemActionProposal>(payload)
                check(validSystemProposal(p) && (action==null||p.action==action)){"系统操作提案无效"}
                proposal=p
                target.checkCurrent()
                val pending=CompletableDeferred<Boolean>()
                lock.locked{
                    if(token!=generation)throw CancellationException("系统操作已取消")
                    approval=pending;mutable.update{it.copy(proposal=p)}
                }
                val decision = withTimeoutOrNull(p.expiresInSeconds * 1000L) { pending.await() }
                if (decision == null) {
                    update(token) { it.copy(error = "确认已过期，请重新准备操作。") }
                    return@launch
                }
                if (!decision) return@launch
                currentCoroutineContext().ensureActive()
                target.checkCurrent()
                beforeSubmit()
                submitted=true
                update(token){it.copy(proposal=null,requiresVerification=true,message="正在提交；连接中断不代表操作成功。")}
                val result=json.parseToJsonElement(target.approveSystem(buildJsonObject{put("id",p.id);put("accepted",true)})).jsonObject
                check(result["id"]?.jsonPrimitive?.content==p.id && result["action"]?.jsonPrimitive?.content==p.action && result["submitted"]?.jsonPrimitive?.boolean==true && result["completed"]?.jsonPrimitive?.boolean==false){"系统操作提交结果无效"}
                update(token){it.copy(message="${systemActionLabel(p.action)}请求已提交，请核对目标实际状态。")}
            } catch (_: TimeoutCancellationException) {
                update(token) {
                    it.copy(error = if (submitted) "等待提交结果超时，请核对目标状态；不要立即重复操作。" else "准备系统操作超时，请重试。")
                }
            } catch (e: CancellationException) {
                throw e
            }
            catch(e:Exception){update(token){it.copy(error=if(submitted)"未能确认提交结果，请核对目标状态；不要立即重复操作。" else e.message ?: "系统操作失败")}}
            finally{
                if(!submitted)proposal?.let{p->withContext(NonCancellable){withTimeoutOrNull(5000){runCatching{target.approveSystem(buildJsonObject{put("id",p.id);put("accepted",false)})}}}}
                lock.locked{if(token==generation){approval=null;mutable.update{it.copy(busy=false,proposal=null)}}}
            }
        }
        job=task;task.start()
    }}
}
