"""Controller on this device (dev.nxnative.android.PhonePad): while a game is on a TV, a monitor or Samsung DeX, the device's screen shows the on-screen
controls and the companion. The page's place (PadPage, on the JVM), and the wiring between the two places' controls."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / 'android/app'
JAVA = APP / 'src/main/java/dev'


def read(rel):
    return (JAVA / rel).read_text(encoding='utf-8')


class Place(unittest.TestCase):
    @unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
    def test_jvm(self):
        with tempfile.TemporaryDirectory() as t:
            subprocess.run(['javac', '-encoding', 'UTF-8', '-d', t, '-sourcepath', str(APP / 'src/main/java'),
                            str(APP / 'src/jvmtest/java/dev/peanuts/touch/PadPageJvmTest.java')], check=True)
            r = subprocess.run(['java', '-cp', t, 'dev.peanuts.touch.PadPageJvmTest'], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertEqual(r.stdout.strip(), 'ok')


class Wiring(unittest.TestCase):
    def test_off_but_for_a_dex_build(self):
        prefs = read('peanuts/PeanutsPrefs.java')
        self.assertIn('getBoolean("phone_pad", DEX)', prefs)
        self.assertIn("getOrElse('false') == 'true'", next(x for x in (APP / 'build.gradle').read_text(encoding='utf-8').splitlines() if x.startswith('def nxDex')))

    def test_one_view_has_the_host(self):
        game = read('nxnative/android/GameActivity.java')
        opened = game[game.index('TouchControls padOpened('):game.index('void padClosed(')]
        self.assertLess(opened.index('ownControls.letGo();'), opened.index('ownControls.relay(true);'))
        closed = game[game.index('void padClosed('):game.index('void padAway(')]
        self.assertLess(closed.index('t.letGo();'), closed.index('ownControls.relay(false);'))
        view = read('nxnative/android/TouchControls.java')
        self.assertIn('if (input && !relayed) Native.touchControlsEnable(', view)
        self.assertIn('int kept = relayed ? nHost :', view)

    def test_menu_opens_on_the_device(self):
        menu = read('nxnative/android/InGamePanel.java')
        self.assertIn('return PhonePad.up() ||', menu)
        self.assertIn('if (phone) PhonePad.menu(bottomPanel);', menu)

    def test_controls_are_back_before_the_screen_is_gone(self):
        screen = read('peanuts/CompanionScreen.java')
        close = screen[screen.index('static void close() {'):]
        self.assertLess(close.index('s.closePad()'), close.index('s.finish()'))


if __name__ == '__main__':
    unittest.main()
