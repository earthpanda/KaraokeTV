package com.earthpanda.karaoketv

import android.Manifest
import android.app.Dialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.*
import android.view.KeyEvent.*
import android.widget.*
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.RecyclerView
import com.earthpanda.karaoketv.VideoIndex.Clip
import com.earthpanda.karaoketv.VideoIndex.Folder
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.*

internal class LocalVideos(private val host:MainActivity) {
    companion object {
        const val REQUEST=804
        const val TREE=805
        private const val WHITE=0xfff1f4fb.toInt()
        private const val SUB=0xffa4aec0.toInt()
        private const val BLUE=0xffa5d8ff.toInt()
        private const val BG=0xff1c1e26.toInt()
        private const val ACTIVE=0xff304252.toInt()
        private const val RED=0xffff526d.toInt()
        private const val CLEAR=Color.TRANSPARENT
        private const val LEFT=KEYCODE_DPAD_LEFT
        private const val RIGHT=KEYCODE_DPAD_RIGHT
        private const val UP=KEYCODE_DPAD_UP
        private const val DOWN=KEYCODE_DPAD_DOWN
    }
    val index=VideoIndex(host.applicationContext)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val decoder=Executors.newFixedThreadPool(2).asCoroutineDispatcher()
    private val images=object:LruCache<String,Bitmap>(6*1024*1024){
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    private var scale=1f
    private var screen:FrameLayout?=null
    private lateinit var list:VerticalGridView
    private lateinit var count:TextView
    private lateinit var add:TextView
    private lateinit var queue:TextView
    private lateinit var videos:TextView
    private lateinit var folders:TextView
    private lateinit var placeholder:FrameLayout
    private var empty:TextView?=null
    private var showFolders=false
    private var filter:Folder?=null
    private var folderPosition=0
    private var roots=listOf<Folder>()
    private var mounted=setOf<String>()
    private val rows=mutableListOf<Clip>()
    private var loadJob:Job?=null
    private var more=false
    private var scanJob:Job?=null
    private var scanCount=0
    private var progressLabel:TextView?=null
    private var modal:Dialog?=null
    private var pickerJob:Job?=null
    private var switchJob:Job?=null
    private var preferred=0
    private var lastPosition=0
    private val permission get()=if(Build.VERSION.SDK_INT>=33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    private fun granted()=host.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED
    private val receiver=object:BroadcastReceiver(){
        override fun onReceive(c:Context,intent:Intent) {
            scope.launch {
                val volumes=withContext(Dispatchers.IO){
                    runCatching { index.drives().map{it.id}.toSet() }.getOrNull()
                } ?: return@launch
                mounted=volumes
                host.localVolumesChanged(volumes)
                if(screen!=null) reload(true)
            }
        }
    }
    init {
        val events=IntentFilter().apply {
            addDataScheme("file")
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
        }
        host.registerReceiver(receiver,events)
    }
    fun destroy(){
        host.unregisterReceiver(receiver)
        detach()
        scope.cancel()
        decoder.close()
        images.evictAll()
        scope.coroutineContext[Job]?.invokeOnCompletion { index.close() }
    }
    fun detach(){
        if(screen!=null && !showFolders)lastPosition=list.selectedPosition.coerceAtLeast(0)
        cancelMove()
        switchJob?.cancel()
        loadJob?.cancel()
        pickerJob?.cancel()
        dismiss()
        if(screen!=null)list.adapter=null
        rows.clear()
        screen=null
        empty=null
    }
    private fun pt(n:Int)=(scale*n).roundToInt()
    private fun surface(color:Int,r:Int=13,border:Boolean=false)=GradientDrawable().apply {
        setColor(color);cornerRadius=pt(r).toFloat()
        if(border)setStroke(pt(2).coerceAtLeast(1),BLUE)
    }
    private fun background(color:Int,active:Int=color)=StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused),surface(ACTIVE,13,true))
        addState(intArrayOf(android.R.attr.state_activated),surface(active))
        addState(intArrayOf(),surface(color))
    }
    private fun <V:View> FrameLayout.put(v:V,x:Int,y:Int,w:Int,h:Int):V {
        addView(v,FrameLayout.LayoutParams(pt(w),pt(h)).apply {leftMargin=pt(x);topMargin=pt(y)})
        return v
    }
    private fun label(s:String,size:Int,color:Int=WHITE,center:Boolean=false)=TextView(host).apply {
        text=s;setTextColor(color);setTextSize(TypedValue.COMPLEX_UNIT_PX,pt(size).toFloat())
        gravity=if(center) Gravity.CENTER else Gravity.CENTER_VERTICAL
        includeFontPadding=false;setSingleLine();ellipsize=TextUtils.TruncateAt.END
    }
    private fun <V:View> V.action(click:()->Unit):V {
        isFocusable=true;isFocusableInTouchMode=true;setDefaultFocusHighlightEnabled(false)
        setOnTouchListener { v,e-> if(e.actionMasked==MotionEvent.ACTION_DOWN)v.requestFocusFromTouch();false }
        setOnClickListener { click() }
        return this
    }
    private fun button(s:String,bg:Int=0xff2a303c.toInt(),click:()->Unit)=label(s,23,WHITE,true).apply {
        background=background(bg,0xff25313c.toInt())
        setPadding(pt(12),0,pt(12),0)
    }.action(click)
    private fun View.keys(block:(Int)->Boolean) {
        setOnKeyListener { _,key,e-> e.action==ACTION_DOWN && block(key) }
    }
    private fun notice(s:String)=Toast.makeText(host,s,Toast.LENGTH_SHORT).show()
    private fun spinner(parent:FrameLayout,x:Int,y:Int)=parent.put(LoadingView(host,scale),x,y,80,80).apply{setLoading(true)}
    private fun tab()=if(showFolders)folders else videos
    private fun sidebar(){host.findViewById<View>(android.R.id.content).findViewWithTag<View>("nav-local")?.requestFocus()}
    fun focus(){ if(screen!=null) tab().requestFocus() }
    fun back():Boolean {
        if(filter==null)return false
        filter=null
        select(true,true)
        return true
    }
    fun create(factor:Float):FrameLayout {
        scale=factor
        val page=FrameLayout(host)
        screen=page
        page.put(label("本地视频",41),0,38,197,67).paint.isFakeBoldText=true
        count=page.put(label("",21,SUB),202,43,970,60)
        add=page.put(button("＋  添加文件夹",0xff284159.toInt()){addFolder()},1280,40,244,64)
        add.setTextColor(BLUE)
        queue=page.put(button("",CLEAR){host.localQueue()},1320,145,204,63)
        queue.setTextColor(SUB)
        val icon=host.getDrawable(R.drawable.player_queue)!!.mutate()
        icon.setTint(SUB);icon.setBounds(0,0,pt(28),pt(28))
        queue.setCompoundDrawables(icon,null,null,null)
        videos=page.put(button("全部视频",CLEAR){select(false)},0,145,176,64)
        folders=page.put(button("文件夹",CLEAR){select(true)},190,145,176,64)
        list=page.put(grid(),0,236,1524,844)
        placeholder=page.put(FrameLayout(host),0,236,1524,844)
        placeholder.isFocusable=false
        add.keys { when(it){ DOWN->queue.requestFocus();LEFT->sidebar();RIGHT,UP->Unit;else->return@keys false };true }
        queue.keys { when(it){ LEFT->folders.requestFocus();UP->add.requestFocus();DOWN->enter();RIGHT->Unit;else->return@keys false };true }
        listOf(videos,folders).forEach { t->
            t.setOnFocusChangeListener { _,on->
                switchJob?.cancel()
                if(on && filter==null && t!=tab())switchJob=scope.launch{
                    delay(200)
                    if(t.hasFocus() && t.isAttachedToWindow)select(t===folders)
                }
            }
            t.keys { key->
                when(key){
                    LEFT->if(t===videos||filter!=null)sidebar() else videos.requestFocus()
                    RIGHT->if(t===videos)folders.requestFocus() else queue.requestFocus()
                    UP->add.requestFocus()
                    DOWN->{if(filter==null && t!==tab())select(t===folders,true) else enter()}
                    else->return@keys false
                };true
            }
        }
        list.setOnKeyInterceptListener { e ->
            if (e.action != ACTION_DOWN) return@setOnKeyInterceptListener false
            val direction = e.keyCode
            if (direction != UP && direction != DOWN) {
                if (target >= 0) move.run()
                return@setOnKeyInterceptListener false
            }
            val current = list.findFocus()?.let { list.findContainingViewHolder(it)?.bindingAdapterPosition }
            val position = if (target >= 0) target else current ?: list.selectedPosition
            val next = position + if (direction == DOWN) 1 else -1
            val size = list.adapter?.itemCount ?: 0
            if (next < 0) {
                cancelMove()
                tab().requestFocus()
            } else if (next < size) {
                target = next
                if (next >= size - 10) more()
                if (!scheduled) {
                    scheduled = true
                    list.postOnAnimation(move)
                }
            } else more()
            true
        }
        list.setOnTouchListener { _,e ->
            if(e.actionMasked == MotionEvent.ACTION_DOWN) cancelMove()
            false
        }
        list.addOnLayoutChangeListener { v,_,_,_,_,_,_,_,_ ->
            if (v === list && target >= 0 && !scheduled && list.hasFocus()) settle()
        }
        list.addOnScrollListener(object:RecyclerView.OnScrollListener(){
            override fun onScrolled(rv:RecyclerView,dx:Int,dy:Int){
                if(dy>0 && (0 until rv.childCount).any{rv.getChildAdapterPosition(rv.getChildAt(it))>=rows.size-8})more()
            }
        })
        refresh()
        reload(true)
        return page
    }
    private var target = -1
    private var scheduled = false
    private fun cancelMove() {
        if (::list.isInitialized) list.removeCallbacks(move)
        scheduled = false
        target = -1
    }
    private fun settle():Boolean {
        val holder = list.findViewHolderForAdapterPosition(target) as? Row ?: return false
        holder.focusColumn()
        if (!holder.itemView.hasFocus()) return false
        cancelMove()
        return true
    }
    private val move = Runnable {
        scheduled = false
        if (screen == null || !list.hasWindowFocus() || !list.hasFocus() ||
            target !in 0 until (list.adapter?.itemCount ?: 0)) cancelMove()
        else if (!settle()) list.setSelectedPosition(target)
    }
    private fun grid()=VerticalGridView(host).apply{
        setNumColumns(1);setHasFixedSize(true);setItemViewCacheSize(6);itemAnimator=null
        setVerticalSpacing(pt(13));setDefaultFocusHighlightEnabled(false)
    }
    private fun enter(){
        if(empty!=null)empty?.requestFocus()
        else if((list.adapter?.itemCount?:0)>0){
            preferred=0
            val h=list.findViewHolderForAdapterPosition(list.selectedPosition.coerceAtLeast(0)) as? Row
            if(h!=null)h.focusColumn() else list.requestFocus()
        }
    }
    private fun select(manage:Boolean,enterAfter:Boolean=false){
        switchJob?.cancel()
        if(filter!=null){back();return}
        if(!showFolders)lastPosition=list.selectedPosition.coerceAtLeast(0)
        showFolders=manage
        tab().requestFocus()
        reload(true,enterAfter)
    }
    private fun reload(keep:Boolean=false,enterAfter:Boolean=false){
        if(screen==null)return
        loadJob?.cancel()
        cancelMove()
        val manage=showFolders&&filter==null
        val pos=if(keep) (if(manage)folderPosition else if(filter==null)lastPosition else 0) else 0
        val hadFocus=list.hasFocus()||empty?.hasFocus()==true
        if(hadFocus)tab().requestFocus()
        videos.visibility=if(filter==null)View.VISIBLE else View.GONE
        folders.text=if(filter==null)"文件夹" else "‹  文件夹"
        folders.translationX=if(filter==null)0f else -pt(190).toFloat()
        videos.isActivated=!showFolders;folders.isActivated=showFolders
        listOf(videos,folders).forEach{it.setTextColor(if(it.isActivated)BLUE else SUB)}
        placeholder.removeAllViews();empty=null
        list.adapter=null
        rows.clear();more=false
        val loading=spinner(placeholder,722,310)
        val key=filter?.key
        loadJob=scope.launch {
            try {
                val data=withContext(Dispatchers.IO){
                    Triple(index.drives().map{it.id}.toSet(),index.folders(),if(manage) emptyList() else index.page(key,"",maxOf(60,pos+15)))
                }
                mounted=data.first;roots=data.second;rows.addAll(data.third)
                loading.setLoading(false)
                val total=roots.sumOf{it.count}
                count.text=filter?.label?:"$total 个视频　·　${roots.size} 个文件夹"
                more=!manage && rows.size<(filter?.count?:total) && rows.isNotEmpty()
                if(manage && roots.isNotEmpty() || rows.isNotEmpty()){
                    list.adapter=Rows(manage)
                    list.setSelectedPosition(pos.coerceAtMost(list.adapter!!.itemCount-1))
                }else {
                    val icon=ImageView(host).apply {
                        setImageResource(R.drawable.player_folder);setColorFilter(BLUE)
                        background=surface(0xff243747.toInt(),38);setPadding(pt(32),pt(32),pt(32),pt(32))
                    }
                    placeholder.put(icon,687,145,150,140)
                    placeholder.put(label("还没有本地视频",32,WHITE,true),372,307,780,60)
                    placeholder.put(label("选择本机、U 盘或移动硬盘中的文件夹，自动扫描子目录",23,SUB,true),210,382,1104,48)
                    placeholder.put(label("仅导入视频，原文件保留在原处",22,SUB,true),210,428,1104,46)
                    empty=placeholder.put(button("＋  选择文件夹",0xff284159.toInt()){addFolder()},632,516,260,68)
                    empty?.keys { when(it){UP->tab().requestFocus();LEFT->sidebar();RIGHT,DOWN->Unit;else->return@keys false};true }
                }
                if(hadFocus||enterAfter){
                    val previous=list
                    previous.post{ if(screen!=null&&list===previous&&tab().hasFocus())enter() }
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                loading.setLoading(false)
                empty=placeholder.put(button("读取失败，重试"){reload()},612,310,300,68)
            }
        }
    }
    private fun more(){
        if(!more||loadJob?.isActive==true ||rows.isEmpty())return
        val key=filter?.key
        val after=rows.last().key
        loadJob=scope.launch {
            try{
                val data=withContext(Dispatchers.IO){index.page(key,after)}
                more=data.size==60
                val start=rows.size
                rows.addAll(data)
                if(data.isNotEmpty())list.adapter?.notifyItemRangeInserted(start,data.size)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){notice("读取失败，请向下重试")}
        }
    }

    fun refresh(){
        if(screen==null)return
        add.text=if(scanJob!=null)"扫描中 · $scanCount" else "＋  添加文件夹"
        queue.text="已点 "+host.localCount()
        for(i in 0 until list.childCount)(list.getChildViewHolder(list.getChildAt(i)) as? Row)?.update()
    }
    private inner class Rows(val manage:Boolean):RecyclerView.Adapter<Row>(){
        override fun getItemCount()=if(manage)roots.size else rows.size
        override fun onCreateViewHolder(parent:ViewGroup,type:Int)=Row(FrameLayout(host),manage)
        override fun onBindViewHolder(holder:Row,position:Int)=holder.bind(position)
        override fun onViewAttachedToWindow(holder:Row){holder.attached()}
        override fun onViewDetachedFromWindow(holder:Row){holder.detached()}
        override fun onViewRecycled(holder:Row){holder.release()}
    }
    private inner class Row(val box:FrameLayout,val manage:Boolean):RecyclerView.ViewHolder(box){
        private val poster=box.put(ImageView(host),if(manage)24 else 14,12,if(manage)100 else 184,100)
        private val time=box.put(label("",17,WHITE,true),117,76,74,30)
        private val x=if(manage)148 else 222
        private val title=box.put(label("",26),x,19,660,47)
        private val info=box.put(label("",20,SUB),x,66,660,36)
        private val source=box.put(label("",20,SUB),896,30,if(manage)130 else 360,64)
        private val controls=mutableListOf<View>()
        private var task:Job?=null
        private var clip:Clip?=null
        private var folder:Folder?=null
        private var online=false
        init{
            box.layoutParams=RecyclerView.LayoutParams(pt(1524),pt(124))
            box.background=background(BG,ACTIVE)
            poster.background=surface(0xff243747.toInt(),10)
            poster.clipToOutline=true
            time.background=surface(0xb2090c16.toInt(),6)
            if(manage){
                listOf("查看","重新扫描","移除").forEachIndexed { col,t->
                    val v=button(t){activate(col)}
                    controls+=box.put(v,intArrayOf(1034,1178,1368)[col],30,if(col==1)174 else 134,64)
                }
            }else repeat(3){ col->
                val v=ImageView(host).action{activate(col)}
                v.setPadding(pt(14),pt(14),pt(14),pt(14))
                v.background=StateListDrawable().apply{
                    addState(intArrayOf(android.R.attr.state_focused),surface(if(col==2)0xff563447.toInt() else BLUE))
                    addState(intArrayOf(),surface(CLEAR))
                }
                controls+=box.put(v,1286+col*73,28,67,67)
            }
            controls.forEachIndexed{ col,v->
                v.setOnFocusChangeListener { _,on->
                    box.isActivated=on
                    if(on && bindingAdapterPosition>=0){
                        if(manage)folderPosition=bindingAdapterPosition else if(filter==null)lastPosition=bindingAdapterPosition
                        if(!manage&&bindingAdapterPosition>=rows.size-8)more()
                        if (target < 0 && col != preferred && controls[preferred].isEnabled) {
                            box.postOnAnimation {
                                if (box.hasFocus() && target < 0 && !box.isInTouchMode) focusColumn()
                            }
                        }
                    }
                    update()
                }
                v.keys { key->
                    if(key!=LEFT&&key!=RIGHT)return@keys false
                    val step=if(key==LEFT)-1 else 1
                    var next=col+step
                    while(next in controls.indices&&!controls[next].isEnabled)next+=step
                    if(next<0)sidebar()
                    if(next in controls.indices){preferred=next;controls[next].requestFocus()}
                    true
                }
            }
            if(manage)title.setOnClickListener{activate(0)}
        }
        fun focusColumn(){
            val col=controls.indices.filter{controls[it].isEnabled}.minByOrNull{kotlin.math.abs(preferred-it)}
            if(col!=null)controls[col].requestFocus()
        }
        fun release(){task?.cancel();poster.setImageDrawable(null);clip=null;folder=null}
        fun bind(pos:Int){
            release()
            val f=if(manage)roots[pos] else rows[pos].folder
            folder=f
            online=f.drive.id in mounted
            poster.scaleType=ImageView.ScaleType.CENTER_INSIDE
            poster.setImageResource(R.drawable.player_folder);poster.setColorFilter(BLUE)
            time.visibility=if(manage)View.GONE else View.VISIBLE
            controls[1].isEnabled=online;controls[0].isEnabled=manage||online
            controls.forEach{it.alpha=if(it.isEnabled)1f else .35f}
            source.setTextColor(if(online)SUB else 0xffedbd82.toInt())
            poster.alpha=if(online)1f else .45f
            if(manage){
                title.text=f.title;info.text=f.label
                source.text=if(online)"${f.count} 个视频" else "设备离线"
                return
            }
            val v=rows[pos];clip=v
            val name=VideoNames.parts(v.filename)
            info.text=listOf(name.second,v.filename.substringAfterLast('.',"").uppercase()).filter{it.isNotEmpty()}.joinToString("　·　")
            val parent=v.key.substringAfter(':').substringBeforeLast('/',"").substringAfterLast('/')
            source.text=if(online) listOf(f.drive.label,parent).filter{it.isNotEmpty()}.joinToString(" / ")
                else "设备离线 · "+f.drive.label
            val seconds=v.duration/1000
            time.text=if(seconds<=0)"--:--" else "%02d:%02d".format(seconds/60,seconds%60)
            update()
            if (box.isAttachedToWindow) attached()
        }
        fun detached(){
            task?.cancel()
            poster.setImageDrawable(null)
            box.isActivated=false
        }
        fun attached(){
            box.isActivated=box.hasFocus()
            val v=clip
            if(v==null || !online){
                poster.setImageResource(R.drawable.player_folder)
                return
            }
            update()
            task?.cancel()
            val cacheKey=v.key+"@"+v.stamp+"-"+v.size
            fun display(bmp:Bitmap){poster.clearColorFilter();poster.scaleType=ImageView.ScaleType.CENTER_CROP;poster.setImageBitmap(bmp)}
            images.get(cacheKey)?.let{display(it);return}
            task=scope.launch {
                delay(90)
                while(list.scrollState!=RecyclerView.SCROLL_STATE_IDLE)delay(80)
                if(!box.isAttachedToWindow)return@launch
                val bmp=withContext(decoder){
                    try{
                        val w=pt(184).coerceAtLeast(1);val h=pt(100).coerceAtLeast(1)
                        if(Build.VERSION.SDK_INT>=29 && v.folder.tree.isEmpty()){
                            try {
                                return@withContext host.contentResolver.loadThumbnail(v.uri,android.util.Size(w,h),null)
                            }catch(_:java.io.IOException){ /* Some providers expose only the source stream. */ }
                        }
                        val reader=MediaMetadataRetriever()
                        try {
                            reader.setDataSource(host,v.uri)
                            if (Build.VERSION.SDK_INT >= 27) {
                                reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
                            } else {
                                val frame = reader.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                    ?: return@withContext null
                                val ratio = minOf(1f, maxOf(w.toFloat() / frame.width, h.toFloat() / frame.height))
                                val thumb = Bitmap.createScaledBitmap(frame, (frame.width * ratio).toInt().coerceAtLeast(1),
                                    (frame.height * ratio).toInt().coerceAtLeast(1), true)
                                if (thumb !== frame) frame.recycle()
                                thumb
                            }
                        } finally {reader.release()}
                    }catch(_:Exception){null}
                }?:return@launch
                images.put(cacheKey,bmp)
                if(clip===v)display(bmp)
            }
        }
        fun update(){
            val v=clip?:return
            val state=host.localState(v.song)
            val current=state and 1!=0
            val playing=state and 2!=0
            val queued=state and 4!=0
            val starred=state and 8!=0
            val text=v.song.title+if(playing)"    ·  正在播放" else if(current)"    ·  当前视频" else ""
            if(title.text.toString()!=text)title.text=text
            title.setTextColor(if(current)BLUE else if(online)WHITE else SUB)
            controls.forEachIndexed { col,it->
                val icon=it as ImageView
                val focused=icon.hasFocus()
                val res=when(col){
                    0->if(playing)R.drawable.player_pause else if(focused)R.drawable.song_action_play_focused else R.drawable.song_action_play
                    1->if(queued&&!current)R.drawable.song_action_remove else if(focused)R.drawable.song_action_add_focused else R.drawable.song_action_add
                    else->if(starred)R.drawable.song_action_favorite_filled else R.drawable.song_action_favorite
                }
                if(icon.tag!=res){icon.setImageResource(res);icon.tag=res}
                icon.setColorFilter(if(col==2)RED else if(focused)0xff102a3d.toInt() else 0xffa7b9cc.toInt())
                icon.contentDescription=when(col){0->if(playing)"暂停" else "播放";1->if(queued&&!current)"从已点移除" else "点歌";else->if(starred)"取消收藏" else "收藏"}+v.song.title
            }
        }
        private fun activate(col:Int) {
            val f=folder?:return
            preferred=col
            if(manage)when(col){
                0->{folderPosition=bindingAdapterPosition;filter=f;reload(false,true)}
                1->scan(f)
                2->remove(f)
            }else clip?.let{host.localAction(it.song,col);refresh()}
        }
    }

    private var picker: FolderPicker? = null

    private fun resetModalContent() {
        pickerJob?.cancel()
        pickerJob = null
        picker = null
        progressLabel = null
    }

    private fun dismiss() {
        resetModalContent()
        modal?.dismiss()
        modal = null
    }

    private fun dialog(title:String, height:Int, create:FrameLayout.()->View?) {
        resetModalContent()
        val d = modal?.takeIf { it.isShowing } ?: Dialog(host,android.R.style.Theme_Material_NoActionBar).apply {
            modal = this
            setOnDismissListener {
                if (modal === this) {
                    modal = null
                    resetModalContent()
                }
            }
            window?.apply {
                setBackgroundDrawable(ColorDrawable(CLEAR))
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(.72f)
                decorView.systemUiVisibility = host.window.decorView.systemUiVisibility
            }
            setOnKeyListener { _, key, event ->
                if (key != KEYCODE_BACK || picker == null) false
                else {
                    if (event.action == ACTION_UP && !event.isCanceled) picker?.up()
                    true
                }
            }
        }
        val body = FrameLayout(host)
        body.background = surface(0xff1a1f2a.toInt(),28)
        body.put(label(title,32),46,28,860,64).apply { tag="heading"; paint.isFakeBoldText=true }
        body.put(button("×",CLEAR){dismiss()},930,28,60,60)
        val first = body.create()
        d.setContentView(body)
        d.window?.setLayout(pt(1030),pt(height))
        if (!d.isShowing) d.show()
        first?.requestFocus()
    }

    private val treeIntent get()=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)

    private fun addFolder() {
        if (scanJob != null) progress() else browse(null)
    }

    private fun browse(folder:Folder?) {
        if (picker == null) {
            dialog("",666) {
                val panel = FolderPicker(this)
                picker = panel
                panel.cancel
            }
        }
        picker?.load(folder)
    }

    /** Device selection, child navigation and returning to a parent share one window and list. */
    private inner class FolderPicker(body: FrameLayout) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val heading = body.findViewWithTag<TextView>("heading")
        private val systemPicker = treeIntent.resolveActivity(host.packageManager) != null
        private val hint = body.put(label(if (systemPicker) "选择视频所在的设备。找不到目录时，可使用「系统选目录」。"
            else "选择视频所在的设备，仅显示系统媒体库中的视频目录。",22,SUB),46,100,940,52)
        private val parent = body.put(button("‹  上一级"){up()},46,100,163,58)
        private val path = body.put(label("",22,SUB),230,100,735,58)
        private val grid = body.put(grid(),46,175,938,350)
        private val message = body.put(label("",23,SUB,true),46,284,938,68)
        private val note = body.put(label("导入此目录和子目录中系统已识别的视频",20,SUB),46,560,504,65)
        private val system = body.put(button("系统选目录"){
            dismiss()
            host.startActivityForResult(treeIntent,TREE)
        },46,560,220,65)
        val cancel = body.put(button("取消"){dismiss()},565,560,140,65)
        private val confirm = body.put(button("导入此文件夹",0xff284159.toInt()){
            if (!busy) current?.let(::scan)
        },728,560,256,65)
        private val loading = body.put(LoadingView(host,scale),475,280,80,80)
        private var current:Folder? = null
        private var entries:List<Folder> = emptyList()
        private var busy = false
        private var version = 0

        init {
            grid.adapter = this
            layout(null)
            message.visibility = View.GONE
        }

        private fun layout(f:Folder?) {
            val root = f == null
            heading.text = if (root) "选择存储位置" else "选择文件夹"
            hint.visibility = if (root) View.VISIBLE else View.GONE
            for (v in listOf(parent,path,note,confirm)) v.visibility = if (root) View.GONE else View.VISIBLE
            path.text = f?.label.orEmpty()
            system.visibility = if (root && systemPicker) View.VISIBLE else View.GONE
            cancel.translationX = if (root) pt(279).toFloat() else 0f
        }

        fun up() {
            val here = current
            if (busy) {
                pickerJob?.cancel()
                loading.setLoading(false)
                busy = false
                if (version == 1) dismiss()
                return
            }
            if (here == null) { dismiss(); return }
            val target = if (here.path.isEmpty()) null else Folder(here.drive,
                VideoNames.dir(here.path.trimEnd('/').substringBeforeLast('/',"")))
            load(target,here.key)
        }

        fun load(folder:Folder?, restore:String?=null) {
            if (busy) return
            val request = ++version
            busy = true
            pickerJob = scope.launch {
                val indicator = launch {
                    delay(180)
                    if (picker === this@FolderPicker) loading.setLoading(true)
                }
                try {
                    val result = withContext(Dispatchers.IO) {
                        if (folder == null) index.drives().map { Folder(it,"") }
                        else index.children(folder).map { Folder(folder.drive,folder.path+it+"/") }
                    }
                    if (picker !== this@FolderPicker || request != version) return@launch
                    current = folder
                    entries = result
                    layout(folder)
                    message.text = if (folder == null) "未找到可用设备" else "没有包含视频的子文件夹"
                    message.visibility = if (result.isEmpty()) View.VISIBLE else View.GONE
                    notifyDataSetChanged()
                    val pos = result.indexOfFirst { it.key == restore }.coerceAtLeast(0)
                    if (result.isNotEmpty()) grid.setSelectedPosition(pos)
                    if (result.isEmpty() || (restore == null && folder != null && folder.path.isNotEmpty())) {
                        if (folder == null) cancel.requestFocus() else confirm.requestFocus()
                    } else {
                        grid.requestFocus()
                        grid.post {
                            if (picker === this@FolderPicker && request == version)
                                grid.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
                        }
                    }
                } catch (e:CancellationException) { throw e }
                catch (e:Exception) { failure(e) { browse(folder) } }
                finally {
                    indicator.cancel()
                    loading.setLoading(false)
                    busy = false
                }
            }
        }

        override fun getItemCount() = entries.size
        override fun onCreateViewHolder(group:ViewGroup,type:Int):RecyclerView.ViewHolder {
            val cell = label("",24).apply {
                layoutParams=RecyclerView.LayoutParams(pt(938),pt(78))
                setPadding(pt(24),0,pt(24),0)
                background=background(0xff252c39.toInt())
                val icon=host.getDrawable(R.drawable.player_folder)!!.mutate()
                icon.setTint(BLUE);icon.setBounds(0,0,pt(33),pt(33))
                setCompoundDrawables(icon,null,null,null);compoundDrawablePadding=pt(22)
            }
            return object:RecyclerView.ViewHolder(cell) {
                init {
                    cell.action {
                        val entry = entries.getOrNull(bindingAdapterPosition) ?: return@action
                        if (busy) return@action
                        if (granted()) load(entry)
                        else {
                            pending=entry
                            dismiss()
                            host.requestPermissions(arrayOf(permission),REQUEST)
                        }
                    }
                }
            }
        }
        override fun onBindViewHolder(h:RecyclerView.ViewHolder,p:Int) {
            (h.itemView as TextView).text=entries[p].title
        }
    }
    private var pending:Folder?=null
    fun permissionResult(){
        val target=pending?:return
        pending=null
        if(granted())browse(target)
        else dialog("无法读取视频",326) {
            put(label("请在应用设置中允许访问视频，或使用系统目录选择器授权。",23,SUB),46,104,940,60)
            put(button("返回"){addFolder()},570,219,160,65)
            put(button("打开设置"){dismiss();host.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+host.packageName)))},750,219,233,65)
        }
    }
    fun treeResult(uri:Uri?){
        if(uri==null)return
        loading {
            val f=withContext(Dispatchers.IO){
                val folder=index.fromTree(uri)
                host.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                folder
            }
            scan(f)
        }
    }
    private fun loading(work:suspend ()->Unit) {
        dialog("选择文件夹",320){spinner(this,475,137);null}
        pickerJob=scope.launch {
            try {work()}catch(e:CancellationException){throw e}
            catch(e:Exception){failure(e){addFolder()}}
        }
    }
    private fun failure(e:Exception,retry:()->Unit){
        val msg=when(e){
            is SecurityException->"没有目录读取权限，请重新授权"
            is IllegalStateException,is IllegalArgumentException->e.message?:"请重新选择目录"
            else->"请检查设备连接或重新选择文件夹"
        }
        dialog("无法读取文件夹",330){
            put(label(msg,23,SUB),46,105,938,60)
            put(button("返回"){dismiss()},595,220,168,65)
            put(button("重试"){retry()},784,220,200,65)
        }
    }
    private fun progress(){
        dialog("扫描视频",365){
            spinner(this,46,115)
            progressLabel=put(label("已找到 $scanCount 个视频",24),164,118,760,67)
            put(label("不复制文件，扫描时可继续点歌",21,SUB),46,256,500,65)
            put(button("取消扫描"){scanJob?.cancel();dismiss()},570,256,185,65)
            put(button("后台扫描",0xff284159.toInt()){dismiss()},776,256,208,65)
        }
    }
    private fun scan(f:Folder) {
        if(scanJob!=null){progress();return}
        if(f.tree.isEmpty()&&!granted()){
            pending=f;dismiss();host.requestPermissions(arrayOf(permission),REQUEST);return
        }
        val parent=roots.firstOrNull { it.contains(f) && it.key!=f.key }
        if(parent!=null){
            dialog("该目录已导入",340) {
                put(label("已包含在 "+parent.label+" 中，新增视频请重新扫描上级目录。",22,SUB),46,108,938,65)
                put(button("取消"){dismiss()},329,230,160,65)
                put(button("重新扫描"){scan(parent)},510,230,200,65)
                put(button("查看原目录"){
                    dismiss()
                    showFolders=true
                    folderPosition=roots.indexOf(parent)
                    filter=parent
                    folders.requestFocus()
                    reload(false,true)
                },730,230,254,65)
            }
            return
        }
        val again=roots.any{it.key==f.key}
        scanCount=0
        progress()
        scanJob=scope.launch {
            try {
                val added=withContext(Dispatchers.IO){
                    index.scan(f){n->host.runOnUiThread{
                        scanCount=n;progressLabel?.text="已找到 $n 个视频"
                        if(screen!=null)add.text="扫描中 · $n"
                    }}
                }
                val front=progressLabel!=null
                if(front)dismiss()
                if(!again && (front || filter?.let(f::contains)==true)){
                    showFolders=false;filter=null;lastPosition=0
                    if(front)videos.requestFocus()
                }
                reload(true,!again&&front)
                notice(if(added==0)"扫描完成，没有新增视频" else "已新增 $added 个视频")
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(screen!=null&&progressLabel!=null)failure(e){if(e is SecurityException)addFolder() else scan(f)}
                else notice("扫描失败，已保留原有记录")
            }finally{scanJob=null;refresh()}
        }
        refresh()
    }
    private fun remove(f:Folder){
        if(scanJob!=null){progress();return}
        dialog("移除文件夹？",389){
            put(label(f.label,23,BLUE),46,95,930,60)
            put(label("移除 ${f.count} 个视频和相关收藏、已点记录，不删除设备上的原文件。",23,SUB),46,161,940,60)
            val cancel=put(button("取消"){dismiss()},580,283,170,65)
            put(button("确认移除",0xff472931.toInt()){
                dismiss()
                scope.launch {
                    try {
                        withContext(Dispatchers.IO){
                            index.remove(f)
                            if(f.tree.isNotEmpty())runCatching{host.contentResolver.releasePersistableUriPermission(Uri.parse(f.tree),Intent.FLAG_GRANT_READ_URI_PERMISSION)}
                        }
                        host.localRemoved(f.key)
                        reload(true)
                        notice("已移除，原文件仍在设备上")
                    } catch(_:Exception){notice("移除失败，请重试")}
                }
            },774,283,210,65)
            cancel
        }
    }
}
