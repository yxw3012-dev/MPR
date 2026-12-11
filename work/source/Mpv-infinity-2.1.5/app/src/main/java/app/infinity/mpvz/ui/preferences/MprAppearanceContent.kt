package app.infinity.mpvz.ui.preferences

import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.ui.text.AnnotatedString
import app.infinity.mpvz.preferences.PlayerPreferences
import app.infinity.mpvz.preferences.preference.collectAsState
import app.infinity.mpvz.ui.player.*
import org.koin.compose.koinInject
import me.zhanghai.compose.preference.ListPreference
import me.zhanghai.compose.preference.SliderPreference

@Composable internal fun MprAppearanceContent() {
  val prefs=koinInject<PlayerPreferences>()
  val controls by prefs.controlsAnimStyle.collectAsState()
  val video by prefs.videoOpenAnimation.collectAsState()
  val nav by prefs.appNavStyle.collectAsState()
  val speed by prefs.animationSpeed.collectAsState()
  fun label(s:String)=when(s){
    "Default"->"默认";"Cinematic Scale"->"电影缩放";"Fluid Expand"->"流畅展开";"Gentle Bounce"->"轻柔回弹"
    "Minimal Fade"->"柔和淡入淡出";"None"->"无动画";"Fade from Black"->"黑场淡入";"Zoom Burst"->"缩放展开"
    "Slide Up"->"向上滑入";"Cinema Bars"->"电影幕布";"Elastic Slide"->"弹性滑动";"Depth Zoom"->"纵深缩放";"Flip Fade"->"翻转淡入";else->s
  }
  OriginalSettingsPage("外观与动画") {
    item { PreferenceSectionHeader("播放器动画",index=1,englishTitle="PLAYER ANIMATION") }
    item { PreferenceCard {
      ListPreference(value=controls,onValueChange=prefs.controlsAnimStyle::set,values=ControlsAnimationStyle.entries,
        valueToText={AnnotatedString(label(it.displayName))},title={Text("完整播放器控件")},summary={Text(label(controls.displayName))})
      PreferenceDivider()
      ListPreference(value=video,onValueChange=prefs.videoOpenAnimation::set,values=VideoOpenAnimation.entries,
        valueToText={AnnotatedString(label(it.displayName))},title={Text("视频打开动画")},summary={Text(label(video.displayName))})
    } }
    item { PreferenceSectionHeader("页面与节奏",index=2,englishTitle="MOTION") }
    item { PreferenceCard {
      ListPreference(value=nav,onValueChange=prefs.appNavStyle::set,values=NavigationAnimStyle.entries,
        valueToText={AnnotatedString(label(it.displayName))},title={Text("设置及原生页面切换")},summary={Text(label(nav.displayName))})
      PreferenceDivider()
      SliderPreference(value=speed,onValueChange=prefs.animationSpeed::set,valueRange=0.5f..2f,
        title={Text("动画时长")},summary={Text("播放器与原生页面 · %.1f 倍".format(speed))},
        sliderValue=speed,onSliderValueChange=prefs.animationSpeed::set)
    } }
  }
}
