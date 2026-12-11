package nodellm.core

fun main() {
    val mib=1L shl 20
    val descriptor=ModelDescriptor("llama","Fit","Q4_K_M",listOf("text"),32768,500*mib,layers=32,keyDimensions=128,valueDimensions=128,kvHeads=8)
    val large=ModelMemory.estimate(descriptor,32768,1600*mib,true)
    check(large.fit=="INSUFFICIENT" && (large.maximumContextTokens ?: 0)>=2048)
    check(ModelFit.assess(large)["fit"]=="REDUCE_CONTEXT")
    check(ModelFit.canConfigure(large,loaded=true) && !ModelFit.canConfigure(large))
    check(ModelFit.assess(large,loaded=true)["fit"]=="LOADED")
    check(ModelFit.assess(large,residentKvBytes=large.estimatedRequiredBytes!!)["fit"]=="AFTER_UNLOAD")
    val tiny=ModelMemory.estimate(descriptor,2048,1,true)
    check(ModelFit.assess(tiny)["fit"]=="INSUFFICIENT")
    check(ModelFit.assess(ModelMemory.estimate(descriptor.copy(architecture="unknown"),2048,2000*mib,false))["fit"]=="UNKNOWN")
    val measured=ModelMemory.estimate(descriptor,2048,2000*mib,true,observedWeights=400*mib)
    check(!ModelMemory.estimate(descriptor,2048,2000*mib,true,observedWeights=0).measuredWeights)
    check(measured.weightsBytes==400*mib && measured.measuredWeights)
    // Regression (23 November, phone): the loaded MiniCPM5 showed "Not enough available RAM" although it was running.
    // Judged as a reload, the instance's own weights and KV buffers are credited back: the same free RAM then fits.
    val need=ModelMemory.estimate(descriptor,2048,Long.MAX_VALUE/4,true,observedWeights=500*mib).estimatedRequiredBytes!!
    val held=500*mib+descriptor.kvBytes(2048)!!
    val newLoad=ModelMemory.estimate(descriptor,2048,need-1,true,observedWeights=500*mib)
    check(newLoad.fit=="INSUFFICIENT" && newLoad.ownCreditBytes==0L && newLoad.budgetBytes==need-1)
    val reload=ModelMemory.estimate(descriptor,2048,need-1,true,observedWeights=500*mib,credit=held)
    check(reload.fit=="LIKELY_FITS" && ModelFit.assess(reload)["fit"]=="LIKELY_FITS") { reload.fit }
    check(reload.ramAvailableBytes==need-1 && reload.budgetBytes==need-1+held && reload.note==ModelMemory.RELOAD_NOTE)
    check((reload.maximumContextTokens ?: 0)>=2048 && reload.assessment()["ownCreditBytes"]==held)
    // Regression (23 November, phone): the engine reported no context buffers ("Not allocated") for the loaded MiniCPM5, so the
    // credit was 0 and no "held" row appeared. The GGUF size (or llama model size) of the loaded weights is credited instead.
    check(ModelMemory.heldByLoadedInstance(descriptor,null,false,0)==500*mib)
    check(ModelMemory.heldByLoadedInstance(descriptor,400*mib,false,10*mib)==410*mib)
    check(ModelMemory.heldByLoadedInstance(descriptor,null,true,10*mib)==10*mib) { "streamed weights are not held in RAM" }
    val fallbackCredit=ModelMemory.heldByLoadedInstance(descriptor,null,false,0)
    val fallbackReload=ModelMemory.estimate(descriptor,2048,need-1,true,observedWeights=null,credit=fallbackCredit)
    check(fallbackReload.fit=="LIKELY_FITS" && fallbackReload.assessment()["ownCreditBytes"]==fallbackCredit) { fallbackReload.fit }
    check(NodeInstructions.effective(NodeInstructions.LEGACY)==NodeInstructions.DEFAULT)
    check(NodeInstructions.HARNESS.startsWith("You are NodeLLM") && NodeInstructions.HARNESS.length in 8500..9800) { "harness prompt present and bounded" }
    check(NodeInstructions.effective("My custom prompt")=="My custom prompt" && NodeInstructions.effective("")=="")
    println("Model fit passed: loaded allocations, smaller viable context, explicit unload scenario, unknown metadata and measured buffers")
}
