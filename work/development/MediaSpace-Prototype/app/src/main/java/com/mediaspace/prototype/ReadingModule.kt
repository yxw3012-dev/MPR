package com.mediaspace.prototype

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable internal fun ReadingModule() {
  val backend=LocalReadingBackend.current
  val snapshot=backend?.state?.collectAsState()?.value
  var pickerCategory by rememberSaveable { mutableStateOf<Int?>(null) }
  val moduleActive=LocalModuleActive.current
  LaunchedEffect(moduleActive){if(moduleActive)backend?.refresh()}
  val state=LocalReading.current;val nav=LocalModuleNavigation.current;val context=LocalContext.current
  var screen by rememberSaveable{mutableStateOf("home")};var trail by rememberSaveable{mutableStateOf(emptyList<String>())}
  var search by remember{mutableStateOf(false)};var menu by remember{mutableStateOf(false)};var query by remember{mutableStateOf("")};var returnSearch by remember{mutableStateOf(false)}
  var dialog by remember{mutableStateOf<String?>(null)};var name by remember{mutableStateOf("")};var error by remember{mutableStateOf("")};var picked by remember{mutableStateOf(setOf<Int>())}
  var selection by remember{mutableStateOf<Set<Int>?>(null)}
  val picker = androidx.activity.compose.rememberLauncherForActivityResult(
    androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
  ) { uris ->
    val target = pickerCategory
    pickerCategory = null
    if (uris.isNotEmpty()) {
      if (picked.isEmpty()) dialog = null
      backend?.importBooks(uris.map { it.toString() }, target)
    }
  }
  var destination by remember{mutableStateOf<Int?>(null)}
  val focus = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(backend){if(backend!=null&&screen.startsWith("reader:")){screen="home";trail=emptyList()}}
  fun open(page:String){selection=null;trail=trail+screen;screen=page;menu=false}
  fun back(){selection=null;menu=false;if(trail.isNotEmpty()){screen=trail.last();trail=trail.dropLast(1)}else screen="home";if(returnSearch){search=true;returnSearch=false}}
  fun reader(id:Int){if(backend!=null){backend.open(id);return};if(state.open(id)){if(search){state.rememberSearch(query);returnSearch=true;search=false};open("reader:$id")}}
  fun selectBook(id: Int) {
    val current = selection
    if (current == null) reader(id)
    else selection = if (id in current) current - id else current + id
  }
  fun startSelection(id: Int) {
    focus.clearFocus()
    keyboard?.hide()
    menu = false
    selection = setOf(id)
  }
  fun showDialog(kind:String){menu=false;name="";error="";picked=emptySet();dialog=kind}
  fun chooseLocalBooks() {
    if (backend != null) {
      pickerCategory = null
      dialog = null
      picker.launch(arrayOf("text/plain", "application/epub+zip", "application/pdf"))
    } else {
      showDialog("pick")
    }
  }
  SideEffect{nav.homes[2]=screen=="home"&&!search&&!menu&&dialog==null&&selection==null}
  BackHandler(menu && !search){menu=false}
  LaunchedEffect(search,returnSearch){if(!search&&!returnSearch){delay(200);query=""}}
  val category=state.categories.firstOrNull{it.id==screen.substringAfter(':',"").toIntOrNull()}
  val visibleBooks = when {
    search -> if (query.isBlank()) emptyList() else state.find(query, category?.members ?: state.books)
    screen == "progress" -> state.inProgress() + state.completed()
    category != null -> category.members.filter { it in state.books }
    else -> state.books
  }.toSet()
  val selectedBooks = selection?.intersect(visibleBooks)
  SideEffect { if (selection != selectedBooks) selection = selectedBooks }
  val menuItems=if(screen=="home")listOf("添加书籍" to R.drawable.ms_ui_add,"设置" to R.drawable.ms_settings) else listOf("新建分类" to R.drawable.ms_ui_add,"添加书籍" to R.drawable.ms_import)
  Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding(),horizontalAlignment=Alignment.CenterHorizontally) {
    if(snapshot?.busy==true)Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).height(40.dp),verticalAlignment=Alignment.CenterVertically){MusicLabel("正在导入 ${(snapshot.progress*100).roundToInt()}%",Modifier.weight(1f),size=12,line=20);QuietTextButton({backend?.cancelImport()}){MusicLabel("取消",size=12,line=20)}}
    Box(Modifier.widthIn(max=440.dp).fillMaxWidth().weight(1f)) {
      MusicPageMotion(MusicScene(screen,trail=trail),canBack=screen!="home"&&!search&&!menu&&dialog==null&&selectedBooks==null,onBack={back()}) { shown ->
        val shownSelection = selectedBooks.takeIf { shown.name == screen && !search }
        when {
          shown.name=="home"->Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(top=24.dp,bottom=32.dp)) {
            MediaHomeTitle("READ.","YOUR WORDS, YOUR SPACE.","01 / READING SPACE")
            Spacer(Modifier.height(24.dp))
            if (state.books.isEmpty()) {
              SheetActionButton("导入第一本书", Modifier.fillMaxWidth(), primary = true, onClick = ::chooseLocalBooks)
              Spacer(Modifier.height(8.dp))
              MusicLabel("支持 PDF、EPUB 和 TXT", size = 12, line = 18, color = MusicVisual.secondary)
            } else {
              MusicEyebrow("02 / CURRENT READ")
              Spacer(Modifier.height(16.dp))
              ReadingBookStack(state, shownSelection, ::selectBook, ::startSelection)
            }
            Spacer(Modifier.height(24.dp))
            MusicEyebrow(if (state.books.isEmpty()) "02 / YOUR LIBRARY" else "03 / YOUR LIBRARY")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
              MediaHomeEntry("我的书架", "按分类找书", Modifier.weight(1f)) { open("books") }
              MediaHomeEntry("阅读进度", "在读与已读完", Modifier.weight(1f)) { open("progress") }
            }
            MusicRule()
          }
          shown.name.startsWith("reader:")->if(backend==null)BookReader(shown.name.substringAfter(':').toIntOrNull()?:state.current,state){back()}else Spacer(Modifier.fillMaxSize())
          else->{
            val shownCategory=state.categories.firstOrNull{it.id==shown.name.substringAfter(':',"").toIntOrNull()}
            val ids=if(shown.name.startsWith("category:"))shownCategory?.members.orEmpty().filter { it in state.books } else state.books.toList()
            val isProgress = shown.name == "progress"
            val inProgress = if (isProgress) state.inProgress() else emptyList()
            val completed = if (isProgress) state.completed() else emptyList()
            Column(Modifier.fillMaxSize()) {
              Row(Modifier.fillMaxWidth().padding(top=8.dp,start=16.dp,end=16.dp).height(40.dp),verticalAlignment=Alignment.CenterVertically) {
                MusicAction(R.drawable.ms_back,"返回阅读",Modifier.height(40.dp),visual=20.dp){if(shownSelection!=null)selection=null else back()}
                Spacer(Modifier.weight(1f))
                if (visibleBooks.isNotEmpty() && shown.name == screen && !search) {
                  BatchAction(shownSelection != null, visual = 18.dp) {
                    selection = if (shownSelection == null) emptySet() else null
                  }
                }
              }
              MediaHeading(if(isProgress)"PROGRESS" else "BOOKS",if(isProgress)"${inProgress.size} 本在读 / ${completed.size} 本读完" else shownCategory?.name?:"${ids.size} BOOKS",true)
              Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(top=8.dp,bottom=24.dp)) {
                if(isProgress) {
                  ReadingCategoryShelf("在读", inProgress, 0, null, shownSelection, ::selectBook, ::startSelection, state)
                  if (inProgress.isEmpty()) MusicLabel("暂无在读书籍", size = 12, line = 18, color = MusicVisual.secondary)
                  Spacer(Modifier.height(28.dp))
                  ReadingCategoryShelf("已读完", completed, 1, null, shownSelection, ::selectBook, ::startSelection, state)
                  if (completed.isEmpty()) MusicLabel("暂无已读完的书籍", size = 12, line = 18, color = MusicVisual.secondary)
                } else {
                  if(shownCategory!=null){
                    ReadingCategoryShelf(shownCategory.name,ids,0,{showDialog("members:"+shownCategory.id)},shownSelection,::selectBook,::startSelection)
                  } else {
                    state.categories.forEachIndexed{index,cat->
                      if(index>0)Spacer(Modifier.height(28.dp))
                      ReadingCategoryShelf(cat.name,cat.members.filter{it in state.books},index,{showDialog("members:"+cat.id)},shownSelection,::selectBook,::startSelection)
                    }
                    val assigned=state.categories.flatMap{it.members}.toSet();val uncategorized=ids.filter{it !in assigned}
                    if(uncategorized.isNotEmpty()||state.categories.isEmpty()){
                      if(state.categories.isNotEmpty())Spacer(Modifier.height(28.dp))
                      ReadingCategoryShelf("未分类",uncategorized,state.categories.size,{showDialog("add")},shownSelection,::selectBook,::startSelection)
                    }
                  }
                }
              }
            }
          }
        }
      }
      if(!screen.startsWith("reader:")) {
        if(menu)Box(Modifier.fillMaxSize().quietClick{menu=false})
        MusicSearchMotion(search,query,{query=it;selection=null},{menu=false;selection=null;search=true},{if(selection!=null)selection=null else search=false},{state.rememberSearch(query)},menu,{selection=null;menu=!menu},{menu=false},{choice->when(choice){"管理分类"->showDialog("manage");"添加书籍"->showDialog(if(category!=null)"members:${category.id}" else "add");"新建分类"->showDialog("new");"设置"->if(backend!=null)backend.settings()else android.widget.Toast.makeText(context,"设置入口已保留",android.widget.Toast.LENGTH_SHORT).show()}},placeholder="搜索本地书籍、作者",menuItems=menuItems+(if(screen!="home")listOf("管理分类" to R.drawable.ms_menu) else emptyList()),menuEnabled=screen!="progress") {
          Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically){MusicLabel(category?.name?:"本地书籍",Modifier.weight(1f),size=14,line=20)};MusicRule(Modifier.padding(horizontal=24.dp))
          if(query.isBlank())RecentSearchHistory(state.searches,{query=it;state.rememberSearch(it)},{state.searches=emptyList()},Modifier.weight(1f))
          else {
            val results by remember(query,category,state) { derivedStateOf { state.find(query,category?.members?:state.books.toList()) } }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal=24.dp)) {
              item { MusicLabel(if(results.isEmpty())"暂无相关内容" else "${results.size} 本书籍",Modifier.padding(vertical=16.dp),size=12,line=20,color=MusicVisual.secondary) }
              itemsIndexed(results,key={_,id->id}) { index, id ->
                val book = bookCatalog[id]
                Column(if (index < 8) Modifier.musicEntrance(index) else Modifier) {
                  Row(
                    Modifier.fillMaxWidth().heightIn(min = 88.dp)
                      .readingBookClick(selectedBooks?.contains(id), { selectBook(id) }, { startSelection(id) })
                      .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    ReadingCover(book, Modifier.size(44.dp, 64.dp), label = null)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                      MusicLabel(book.title, size = 14, line = 20, maxLines = 2)
                      val details = listOf(book.author, state.position(id)).filter(String::isNotBlank)
                      MusicLabel(details.joinToString(" · "), size = 11, line = 16, color = MusicVisual.secondary)
                    }
                    if (selectedBooks != null) BatchCheckboxGlyph(id in selectedBooks, Modifier.size(26.dp))
                  }
                  MusicRule()
                }
              }
            }
          }
        }
      }
      BackHandler(selectedBooks != null && dialog == null) { selection = null }
    }
    if (selectedBooks != null) {
      ReadingSelectionBar(
        count = selectedBooks.size,
        all = visibleBooks.isNotEmpty() && selectedBooks == visibleBooks,
        onAll = { selection = if (selectedBooks == visibleBooks) emptySet() else visibleBooks },
        onAdd = { destination = null; showDialog("selection:add") },
        onRemove = category?.let { target ->
          { state.removeCategoryMembers(target.id, selectedBooks); selection = null }
        },
        onDone = { selection = null },
      )
    }
  }
  val result = snapshot?.importResult
  if (result != null) {
    val target = state.categories.firstOrNull { it.id == result.category }
    val categorized = target?.members.orEmpty().count { id -> bookCatalog.getOrNull(id)?.key in result.keys }
    val summary = buildString {
      append("新导入 ${result.added} 本，书架已有 ${result.existing} 本，失败 ${result.failures.size} 本。")
      if (target != null) append("本批书籍中，$categorized 本已在「${target.name}」。")
      else if (result.category != null) append("原分类已移除，可在书架查看。")
    }
    MediaDialog(if(result.cancelled)"导入已取消" else "导入结果",summary,{backend?.clearError()},"完成",{backend?.clearError()},showCancel=false) {
      LazyColumn(Modifier.heightIn(max=280.dp)) {
        items(result.failures) { (file,reason) -> MusicLabel("$file · $reason",maxLines=4) }
      }
    }
  } else snapshot?.error?.let{message->MediaDialog("阅读",message,{backend?.clearError()},"确定",{backend?.clearError()}){}}
  dialog?.let{kind->when(kind) {
    "selection:add" -> {
      val choices = state.categories.filter { target -> selectedBooks.orEmpty().any { it !in target.members } }
      val target = choices.firstOrNull { it.id == destination }
      MediaDialog("加入分类", "已选 ${selectedBooks.orEmpty().size} 本书", { dialog = null }, "加入", {
        target?.let { state.addToCategory(it.id, selectedBooks.orEmpty()) }
        dialog = null
        selection = null
      }, target != null) {
        Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
          choices.forEach { choice ->
            Row(
              Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.RadioButton) { destination = choice.id },
              verticalAlignment = Alignment.CenterVertically,
            ) {
              MusicLabel(choice.name, Modifier.weight(1f))
              if (choice.id == destination) MusicAsset(R.drawable.ms_check, Modifier.size(20.dp), tint = MusicVisual.ink)
            }
          }
        }
        QuietTextButton({ showDialog("selection:new") }) { MusicLabel("新建分类") }
      }
    }
    "selection:new" -> MediaDialog("新建分类", "将所选书籍加入新分类。", { dialog = "selection:add" }, "创建并加入", {
      val id = state.createCategory(name)
      if (id == null) error = "请输入不同的分类名称"
      else {
        state.addToCategory(id, selectedBooks.orEmpty())
        dialog = null
        selection = null
      }
    }, name.isNotBlank()) {
      MediaNameField(name, { name = it; error = "" }, "输入分类名称")
      if (error.isNotEmpty()) MusicLabel(error, size = 11, line = 16, color = Color(0xFFD92D20))
    }
    "manage"->CollectionManager(if(category!=null)listOf(category) else state.categories.toList(),"分类",{dialog=null},{id,n->state.renameCategory(id,n)},{id,ids->state.removeCategoryMembers(id,ids)},{id->state.deleteCategory(id);if(category!=null){dialog=null;back()}},{id->bookCatalog[id].title},{id->bookCatalog[id].cover})
    "new"->MediaDialog("新建分类","为书架创建一个分类。",{dialog=null},"创建分类",{val id=state.createCategory(name);if(id==null)error="请输入不同的分类名称" else{dialog=null;open("category:$id")}},name.isNotBlank()){MediaNameField(name,{name=it;error=""},"输入分类名称");if(error.isNotEmpty())MusicLabel(error,size=11,line=16,color=Color(0xFFD92D20))}
    "add"->MediaDialog("添加书籍","从此设备导入书籍，继续你的阅读。",{dialog=null},"选择本地文件",::chooseLocalBooks){Box(Modifier.fillMaxWidth().height(40.dp).background(MusicVisual.surface,RoundedCornerShape(8.dp)).padding(horizontal=16.dp),contentAlignment=Alignment.CenterStart){MusicLabel("EPUB / PDF / TXT",size=12,line=20,color=MusicVisual.secondary)}}
    else->{val members=kind.startsWith("members:");val target=kind.substringAfter(':',"").toIntOrNull();val existing=state.categories.firstOrNull{it.id==target}?.members.orEmpty();val choices=if(members)state.books.filter{it !in existing} else bookCatalog.map{it.id}.filter{it !in state.books};MediaDialog(if(members)"选择分类书籍" else "选择书籍","${picked.size} 本已选择",{dialog=null},"添加",{val added=if(members)state.addToCategory(target?:-1,picked) else state.importBooks(picked);dialog=null;android.widget.Toast.makeText(context,"已添加 "+added+" 本到"+(if(members)"分类" else "书架"),android.widget.Toast.LENGTH_SHORT).show()},picked.isNotEmpty()){
      if (members && backend != null && target != null && snapshot?.busy != true) {
        QuietTextButton({
          pickerCategory = target
          picker.launch(arrayOf("text/plain", "application/epub+zip", "application/pdf"))
        }) { MusicLabel("从设备导入") }
      }
      Column(Modifier.heightIn(max=280.dp).verticalScroll(rememberScrollState())){choices.forEach{id->val book=bookCatalog[id];MediaPickerRow(book.title,listOf(book.author,book.format).filter(String::isNotBlank).joinToString(" · "),book.cover,id in picked){picked=if(id in picked)picked-id else picked+id}}}}}
  }}
}
@Composable private fun ReadingBookStack(
  state: ReadingState,
  selection: Set<Int>?,
  onClick: (Int) -> Unit,
  onLongClick: (Int) -> Unit,
) {
  val ids = state.books.toList()
  if (ids.isEmpty()) return
  val preferredBook = state.recentBook()
  val initialPage = if (preferredBook == null) 0 else ids.indexOf(preferredBook).coerceAtLeast(0)
  val scope=rememberCoroutineScope()
  val pager = rememberPagerState(initialPage = initialPage, pageCount = { ids.size })
  LaunchedEffect(ids, initialPage) {
    if (pager.currentPage != initialPage) pager.scrollToPage(initialPage)
  }
  BoxWithConstraints(Modifier.fillMaxWidth().height(232.dp)) {
    val pageWidth=(maxWidth*.58f).coerceAtMost(224.dp)
    val baseGestures=LocalViewConfiguration.current
    val bookGestures=remember(baseGestures){object:ViewConfiguration by baseGestures{override val touchSlop=baseGestures.touchSlop*.65f}}
    CompositionLocalProvider(LocalViewConfiguration provides bookGestures){
    HorizontalPager(pager,Modifier.fillMaxSize(),pageSize=PageSize.Fixed(pageWidth),contentPadding=PaddingValues(horizontal=(maxWidth-pageWidth)/2),pageSpacing=12.dp,beyondViewportPageCount=2,key={ids[it]}) {page->
      val book=bookCatalog[ids[page]];val painter=if(book.key.isEmpty())painterResource(book.cover)else null
      val ratio=painter?.intrinsicSize?.let{if(it.height>0)it.width/it.height else .71f}?:readingCoverRatio(book)
      val coverWidth=(216.dp*ratio).coerceAtMost(pageWidth-10.dp);val coverHeight=coverWidth/ratio
      Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        Box(Modifier.width(coverWidth).height(coverHeight).graphicsLayer {
          val offset=(pager.currentPage-page)+pager.currentPageOffsetFraction;val distance=abs(offset).coerceAtMost(1f)
          scaleX=1f-.16f*distance;scaleY=scaleX;translationY=24.dp.toPx()*distance
          rotationY=-4f+offset.coerceIn(-1f,1f)*12f;cameraDistance=12f*density;alpha=1f
        }.readingCoverShadow().readingBookClick(
          selection?.contains(book.id),
          {
            if (selection != null || page == pager.currentPage) onClick(book.id)
            else scope.launch { pager.animateScrollToPage(page) }
          },
          { onLongClick(book.id) },
          clickLabel = if (page == pager.currentPage) "打开书籍" else "查看书籍",
        )) {
          ReadingCover(book,Modifier.fillMaxSize())
          Box(Modifier.fillMaxHeight().width(7.dp).background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha=.15f),Color.Transparent))))
          if (selection != null) ReadingBookCheck(book.id in selection, Modifier.align(Alignment.TopEnd))
        }
      }
    }
    }
  }
  val selectedId = ids.getOrElse(pager.currentPage) { ids[initialPage] }
  val selected = bookCatalog[selectedId]
  Column(
    Modifier.fillMaxWidth().heightIn(min = 48.dp)
      .readingBookClick(selection?.contains(selectedId), { onClick(selectedId) }, { onLongClick(selectedId) })
      .padding(top = 8.dp, bottom = 4.dp),
  ) {
    MusicLabel(selected.title, size = 18, line = 24, maxLines = 2)
    Spacer(Modifier.height(4.dp))
    val started = state.started(selectedId)
    val action = if (state.progress(selectedId) >= 1f) "已读完 · 再次打开" else if (started) "继续阅读" else "开始阅读"
    val location = state.position(selectedId).takeIf { started && it.isNotBlank() && it != "未读" }
    MusicLabel(
      if (location == null) action else "$action · $location",
      size = 12, line = 18, color = MusicVisual.secondary, maxLines = 2,
    )
  }
}

@Composable private fun ReadingCategoryShelf(
  title: String,
  ids: List<Int>,
  index: Int,
  onAdd: (() -> Unit)?,
  selection: Set<Int>?,
  onClick: (Int) -> Unit,
  onLongClick: (Int) -> Unit,
  progressState: ReadingState? = null,
) {
  Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.weight(1f)) { MusicEyebrow((index + 2).toString().padStart(2, '0') + " / " + title) }
    MusicLabel(ids.size.toString(), size = 10, line = 16, color = MusicVisual.secondary, editorial = true)
    if (onAdd != null && selection == null) MusicAction(R.drawable.ms_ui_add, "向${title}添加书籍", Modifier.size(48.dp), visual = 16.dp, onClick = onAdd)
  }
  AnimatedVisibility(
    ids.isNotEmpty(),
    enter = fadeIn(tween(220)) + expandVertically(tween(220)),
    exit = fadeOut(tween(120)) + shrinkVertically(tween(220)),
  ) {
    Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
      Box(Modifier.fillMaxWidth().padding(top = 148.dp).height(4.dp).background(Brush.verticalGradient(listOf(Color.White, Color(0xFFF2F2F0)))))
      Box(Modifier.fillMaxWidth().padding(top = 152.dp).height(5.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .045f), Color.Transparent))))
      val base = LocalViewConfiguration.current
      val horizontal = remember(base) {
        object : ViewConfiguration by base { override val touchSlop = base.touchSlop * .65f }
      }
      val titleLine = 16
      val titleHeight = with(LocalDensity.current) { (titleLine * 2).sp.toDp() }
      CompositionLocalProvider(LocalViewConfiguration provides horizontal) {
        LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
          items(ids, key = { it }) { id ->
            val book = bookCatalog[id]
            val painter = if (book.key.isEmpty()) painterResource(book.cover) else null
            val ratio = painter?.intrinsicSize?.let { if (it.height > 0) it.width / it.height else .71f }
              ?: readingCoverRatio(book)
            Column(Modifier.width(104.dp)
              .readingBookClick(selection?.contains(id), { onClick(id) }, { onLongClick(id) })
              .padding(bottom = 4.dp)) {
              BoxWithConstraints(Modifier.fillMaxWidth().height(148.dp), contentAlignment = Alignment.BottomCenter) {
                val height = (maxWidth / ratio).coerceAtMost(144.dp)
                ReadingCover(book, Modifier.height(height).aspectRatio(ratio).readingCoverShadow(false), label = null)
                if (selection != null) ReadingBookCheck(id in selection, Modifier.align(Alignment.TopEnd))
              }
              Spacer(Modifier.height(12.dp))
              Box(Modifier.heightIn(min = titleHeight)) {
                MusicLabel(
                  book.title,
                  size = 12,
                  line = titleLine,
                  color = MusicVisual.secondary,
                  maxLines = 2,
                )
              }
              if (progressState != null) {
                val location = progressState.position(id)
                if (location.isNotBlank()) MusicLabel(location, size = 11, line = 16, color = MusicVisual.secondary, maxLines = 2)
                Spacer(Modifier.height(4.dp))
                val progress = progressState.progress(id).coerceIn(0f, 1f)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                  Box(Modifier.weight(1f).height(3.dp).background(Color(0xFFE5E9E5))) {
                    Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Color(0xFF527561)))
                  }
                  Spacer(Modifier.width(6.dp))
                  MusicLabel("${(progress * 100).roundToInt()}%", size = 10, line = 16, color = MusicVisual.secondary, editorial = true)
                }
              }
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.readingBookClick(
  checked: Boolean?,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
  clickLabel: String = "打开书籍",
): Modifier = if (checked != null) {
  toggleable(value = checked, role = Role.Checkbox, onValueChange = { onClick() })
} else {
  combinedClickable(role = Role.Button, onClickLabel = clickLabel, onLongClickLabel = "多选书籍",
    onLongClick = onLongClick, onClick = onClick)
}

@Composable private fun ReadingBookCheck(checked: Boolean, modifier: Modifier) {
  Box(modifier.padding(4.dp).size(32.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
    BatchCheckboxGlyph(checked, Modifier.size(24.dp))
  }
}

@Composable private fun ReadingSelectionBar(
  count: Int,
  all: Boolean,
  onAll: () -> Unit,
  onAdd: () -> Unit,
  onRemove: (() -> Unit)?,
  onDone: () -> Unit,
) {
  Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().background(Color.White)) {
    MusicRule()
    Row(
      Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      MusicLabel("已选 $count 本", Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        size = 13, line = 20)
      BatchIconButton(if (all) "取消全选" else "全选", true, Modifier.width(48.dp), onAll) {
        RangeSelectGlyph(if (all) 1f else 0f, Modifier.size(24.dp))
      }
      TextButton(onClick = onAdd, enabled = count > 0) { androidx.compose.material3.Text("加入分类") }
      if (onRemove != null) {
        TextButton(onClick = onRemove, enabled = count > 0) { androidx.compose.material3.Text("移出分类") }
      }
      BatchIconButton("完成多选", true, Modifier.width(48.dp), onDone) {
        MusicAsset(R.drawable.ms_check, Modifier.size(24.dp), tint = MusicVisual.ink)
      }
    }
  }
}

@Composable private fun BookReader(id:Int,state:ReadingState,onBack:()->Unit) {
  val book=bookCatalog[id];val page=state.page(id).coerceAtLeast(1)
  Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){MusicAction(R.drawable.ms_back,"返回书架",Modifier.height(40.dp),visual=20.dp,onClick=onBack);MusicLabel(book.title,Modifier.weight(1f),size=14,line=20);MusicLabel("$page / ${book.total}",size=11,line=16,color=MusicVisual.secondary,editorial=true)}
    MusicRule(Modifier.padding(horizontal=24.dp))
    AnimatedContent(page,modifier=Modifier.weight(1f).fillMaxWidth(),label="reader page") { currentPage->
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        MusicLabel(book.title,size=22,line=32);Spacer(Modifier.height(8.dp));MusicLabel(book.author,size=12,line=20,color=MusicVisual.secondary);Spacer(Modifier.height(32.dp))
        listOf("光从窗边慢慢移过，在纸页上停留。走过的路、看过的山海，渐渐成为记忆里安静的一部分。","我们把日常的一小段留在这里。清晨的风经过树梢，街角传来轻轻的脚步声，时间于是有了可以触摸的形状。","有些故事不急着抵达结尾。读到这里，不妨停一停，再继续向前。","第 $currentPage 页").forEach{text->MusicLabel(text,size=17,line=30,maxLines=12);Spacer(Modifier.height(24.dp))}
      }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=24.dp)) {
      MusicSeekBar(state.progress(id),{state.seek(id,(it*book.total).roundToInt().coerceAtLeast(1))})
      Row(Modifier.fillMaxWidth().padding(bottom=12.dp),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        SheetActionButton("上一页",Modifier.weight(1f),enabled=page>1){state.seek(id,page-1)}
        SheetActionButton(if(page>=book.total)"已读完" else "下一页",Modifier.weight(1f),enabled=page<book.total){state.seek(id,page+1)}
      }
    }
  }
}





/** A single faint contact shadow, faded through page transitions without elevation layers. */
@Composable private fun Modifier.readingCoverShadow(animate:Boolean=true):Modifier {
  val ready=LocalMusicEntranceReady.current&&LocalModuleActive.current
  val opacity=remember{Animatable(if(animate)0f else 1f)}
  LaunchedEffect(ready,animate){if(animate)opacity.animateTo(if(ready)1f else 0f,tween(180)) else opacity.snapTo(1f)}
  return drawBehind {
    val depth=5.dp.toPx()
    drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha=.08f*opacity.value),Color.Transparent),startY=size.height,endY=size.height+depth),topLeft=Offset(-1.dp.toPx(),size.height),size=Size(size.width+2.dp.toPx(),depth))
  }
}






