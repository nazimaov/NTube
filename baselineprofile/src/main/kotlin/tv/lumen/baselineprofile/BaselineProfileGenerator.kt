package tv.lumen.baselineprofile

import android.os.SystemClock
import android.view.KeyEvent
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.UiDevice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Обычный путь пользователя с пульта: запуск, прокрутка «Главной», затем по меню «Музыка», «Кино», «Обзор»,
 * «Детское» с прокруткой карточек. Нужна сеть: экраны должны загрузить видео.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(packageName = "tv.lumen.app", includeInStartupProfile = true) {
        pressHome()
        startActivityAndWait()
        pause(LOAD_MS)
        browse(device)
        // Back на корневом экране ставит фокус в меню; Вниз — следующий раздел, OK — открыть его
        repeat(SECTIONS) {
            key(device, KeyEvent.KEYCODE_BACK)
            key(device, KeyEvent.KEYCODE_DPAD_DOWN)
            key(device, KeyEvent.KEYCODE_DPAD_CENTER)
            pause(LOAD_MS)
            browse(device)
        }
    }

    /** Прокрутка карточек: вправо по ряду, вниз на следующие ряды и обратно. */
    private fun browse(device: UiDevice) {
        repeat(5) { key(device, KeyEvent.KEYCODE_DPAD_RIGHT) }
        repeat(2) { key(device, KeyEvent.KEYCODE_DPAD_DOWN) }
        repeat(4) { key(device, KeyEvent.KEYCODE_DPAD_RIGHT) }
        repeat(4) { key(device, KeyEvent.KEYCODE_DPAD_LEFT) }
        repeat(2) { key(device, KeyEvent.KEYCODE_DPAD_UP) }
        repeat(5) { key(device, KeyEvent.KEYCODE_DPAD_LEFT) }
    }

    private fun key(device: UiDevice, code: Int) {
        device.pressKeyCode(code)
        pause(KEY_MS)
    }

    private fun pause(ms: Long) = SystemClock.sleep(ms)

    private companion object {
        const val LOAD_MS = 8_000L
        const val KEY_MS = 400L
        const val SECTIONS = 4 // Музыка, Кино, Обзор, Детское
    }
}
