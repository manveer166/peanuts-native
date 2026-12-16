"""The companion on a Pixel Watch (android/watch/README.md): the shared messages on the JVM (WatchProtoJvmTest), and the rules that keep the phone's build
the same without -PnxWatch: the launcher reaches the watch link only by name (WatchHook), and every place that shows the page reads the host through PageTap."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
PEANUTS = ROOT / 'android/app/src/main/java/dev/peanuts'
LINK = ROOT / 'android/app/src/watch/java/dev/peanuts/watch/WatchLink.java'
WATCH = ROOT / 'android/watch'
PROTO = WATCH / 'src/shared/java/dev/peanuts/watch/WatchProto.java'


def read(p):
    return Path(p).read_text(encoding='utf-8')


class Proto(unittest.TestCase):
    @unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
    def test_jvm(self):
        with tempfile.TemporaryDirectory() as t:
            subprocess.run(['javac', '-encoding', 'UTF-8', '-Xlint:all', '-Werror', '-d', t, str(PROTO),
                            str(WATCH / 'src/jvmtest/java/dev/peanuts/watch/WatchProtoJvmTest.java')], check=True)
            r = subprocess.run(['java', '-cp', t, 'dev.peanuts.watch.WatchProtoJvmTest'], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertEqual(r.stdout.strip(), 'ok')

    def test_capabilities_match(self):
        p = read(PROTO)
        cap = lambda name: re.search(r'%s = "([a-z_]+)"' % name, p).group(1)
        self.assertIn('<item>%s</item>' % cap('CAP_WATCH'), read(WATCH / 'src/main/res/values/wear.xml'))
        self.assertIn('<item>%s</item>' % cap('CAP_PHONE'), read(ROOT / 'android/app/src/watch/res/values/wear.xml'))


class Phone(unittest.TestCase):
    def test_hook_names_the_link(self):
        hook, link = read(PEANUTS / 'WatchHook.java'), read(LINK)
        self.assertIn('Class.forName("dev.peanuts.watch.WatchLink")', hook)
        for sig, java in (('start", Activity.class, String.class', 'public static void start(Activity game, String gameName)'),
                          ('away")', 'public static void away()'), ('back", Activity.class', 'public static void back(Activity game)'),
                          ('stop")', 'public static void stop()')):
            self.assertIn(sig, hook)
            self.assertIn(java, link)

    def test_main_code_never_names_the_link(self):
        # Without -PnxWatch the class is not there: only WatchHook may say its name, and only as a string
        for f in PEANUTS.rglob('*.java'):
            src = read(f)
            self.assertNotIn('import dev.peanuts.watch', src, f.name)
            self.assertNotIn('com.google.android.gms', src, f.name)

    def test_pages_read_the_host_through_pagetap(self):
        # A frame and a pulse are handed out once: two readers of Bridge directly missed each other's
        page = read(PEANUTS / 'CompanionPage.java')
        for call in ('Bridge.frame(', 'Bridge.frameAgain(', 'Bridge.hapticPulse(', 'Bridge.panel(', 'Bridge.present(', 'Bridge.touch('):
            self.assertNotIn(call, page, call)
        self.assertNotIn('Bridge.present(', read(PEANUTS / 'Companion.java'))
        tap = read(PEANUTS / 'PageTap.java')
        self.assertIn('int now = here || watch ? 1 : 0;', tap)   # shown while either shows it

    def test_direct_link_needs_the_key(self):
        # The Wi-Fi link listens on the phone's Wi-Fi address only, and takes a connection only with the one-time key sent over the Data Layer
        link = read(LINK)
        self.assertIn('s.bind(new InetSocketAddress(a, 0), 2);', link)
        self.assertNotIn('new ServerSocket(0', link)
        self.assertIn('MessageDigest.isEqual(key, (byte[]) m[1])', link)
        self.assertIn('offerKey = null;   // once', link)
        self.assertIn('sendDataLayer(node, WatchProto.WIFI', link)   # the key never goes over the link it opens

    def test_lifecycle_hooks(self):
        c = read(PEANUTS / 'Companion.java')
        self.assertIn('WatchHook.start(game, decidingGameName);', c)
        self.assertIn('WatchHook.away();', c)
        self.assertIn('WatchHook.back(game);', c)
        self.assertIn('WatchHook.stop();', c)
        self.assertIn('!WatchHook.viewing()', c[c.index('static boolean besideFree'):])

    def test_build_flag(self):
        g = read(ROOT / 'android/app/build.gradle')
        self.assertIn("nxWatch needs AndroidX", g)
        self.assertIn("java.srcDirs += ['src/watch/java', '../watch/src/shared/java']", g)
        self.assertIn("if (nxWatch) dependencies { implementation 'com.google.android.gms:play-services-wearable:", g)


class WatchApp(unittest.TestCase):
    def test_same_application_id_as_the_phone(self):
        # The Data Layer joins only apps with the same ID and key
        phone = read(ROOT / 'android/app/build.gradle')
        watch = read(WATCH / 'build.gradle')
        self.assertIn('applicationId nxApp ? "dev.nxnative.android.$nxAppId" : \'dev.nxnative.android\'', phone)
        self.assertIn('applicationId nxApp ? "dev.nxnative.android.$nxAppId" : \'dev.nxnative.android\'', watch)

    def test_same_play_services_version(self):
        v = lambda s: re.search(r"play-services-wearable:([0-9.]+)", s).group(1)
        self.assertEqual(v(read(ROOT / 'android/app/build.gradle')), v(read(WATCH / 'build.gradle')))


if __name__ == '__main__':
    unittest.main()
