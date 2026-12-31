"""Pure local frontend contract, JS syntax and real PCM sample calculations."""
import html.parser
import re
import shutil
import subprocess
import unittest
from console_page import render_console
from text_studio_page import STUDIO_WAVEFORM_JS

class PageParser(html.parser.HTMLParser):
    def __init__(self):
        super().__init__()
        self.ids = []
        self.elements = {}
        self.external = []
        self.scripts = []
        self._script = False
    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if "id" in a:
            self.ids.append(a["id"])
            self.elements[a["id"]] = (tag, a)
        if tag in ("script", "link", "img") and (a.get("src") or a.get("href")):
            self.external.append(a.get("src") or a.get("href"))
        if tag == "script": self._script = True
    def handle_data(self, data):
        if self._script: self.scripts.append(data)
    def handle_endtag(self, tag):
        if tag == "script": self._script = False

class StudioFrontendTests(unittest.TestCase):
    def setUp(self):
        self.page = render_console("test-only-csrf", False, "test-region", "", [""])
        self.parser = PageParser()
        self.parser.feed(self.page)

    def test_integrated_tabs_auth_and_no_static_artifacts(self):
        self.assertEqual(len(self.parser.ids), len(set(self.parser.ids)))
        for item in ("overview", "studio", "tabOverview", "tabStudio", "studioText",
                     "studioEngine", "studioVoice", "studioGenerate", "studioCurrent",
                     "studioWave", "studioAudio", "studioHistoryList", "pair", "exitService"):
            self.assertIn(item, self.parser.ids)
        self.assertEqual(self.parser.external, [])
        self.assertNotIn("@STUDIO_", self.page)
        self.assertIn('id="studio" class="studio" role="tabpanel"', self.page)
        self.assertIn('X-InkReader-Console', self.page)
        self.assertIn('X-InkReader-Session', self.page)
        for contract in ("capabilities", "create", "resume", "cancel", "delete",
                         "list", "detail?id=", "audio?id="):
            self.assertIn(contract, self.page)
        self.assertNotIn("Math.random()", self.page)
        self.assertIn("URL.createObjectURL(b)", self.page)
        self.assertIn("URL.revokeObjectURL", self.page)
        self.assertIn('textContent', self.page)
        self.assertIn('function startTab()', self.page)

    def test_speed_and_pitch_reset_buttons_are_separate(self):
        for target in ("Rate", "Pitch"):
            tag, attrs = self.parser.elements["studioReset" + target]
            self.assertEqual(tag, "button")
            self.assertEqual(attrs["type"], "button")
            self.assertTrue(attrs.get("aria-label"))
            self.assertEqual(self.parser.elements["studio" + target][1]["value"], "1")
            self.assertIn("studio" + target + "Value", self.parser.ids)

    @unittest.skipUnless(shutil.which("node"), "Node unavailable")
    def test_reset_events_only_restore_the_corresponding_input(self):
        handlers = re.findall(r'^\$\("studioReset(?:Rate|Pitch)"\)\.addEventListener\("click".*?\);$', "\n".join(self.parser.scripts), re.M)
        self.assertEqual(len(handlers), 2)
        setup = """
const assert=require("node:assert/strict");
const rate={value:"1.75",defaultValue:"1"},pitch={value:".75",defaultValue:"1"};
const callbacks={};let updates=0;
const $=id=>({addEventListener:(type,fn)=>{assert.equal(type,"click");callbacks[id]=fn}});
function updateForm(){updates++}
"""
        verify = """
callbacks.studioResetRate();
assert.equal(rate.value,"1");assert.equal(pitch.value,".75");
rate.value="2.1";callbacks.studioResetPitch();
assert.equal(rate.value,"2.1");assert.equal(pitch.value,"1");assert.equal(updates,2);
"""
        result = subprocess.run(["node", "-"], input=setup+"\n".join(handlers)+verify,
                                text=True, encoding="utf-8", capture_output=True, timeout=20)
        self.assertEqual(result.returncode, 0, result.stderr)

    @unittest.skipUnless(shutil.which("node"), "Node unavailable")
    def test_complete_embedded_javascript_syntax(self):
        r = subprocess.run(["node", "--check", "-"], input="\n".join(self.parser.scripts),
                           text=True, encoding="utf-8", capture_output=True, timeout=20)
        self.assertEqual(r.returncode, 0, r.stderr)

    @unittest.skipUnless(shutil.which("node"), "Node unavailable")
    def test_waveform_is_derived_from_actual_pcm_and_rejects_bad_data(self):
        check = r"""
const assert=require("node:assert/strict");
function wav(samples,rate=8000){
 const b=Buffer.alloc(44+samples.length*2);
 b.write("RIFF",0);b.writeUInt32LE(b.length-8,4);b.write("WAVEfmt ",8);
 b.writeUInt32LE(16,16);b.writeUInt16LE(1,20);b.writeUInt16LE(1,22);
 b.writeUInt32LE(rate,24);b.writeUInt32LE(rate*2,28);b.writeUInt16LE(2,32);b.writeUInt16LE(16,34);
 b.write("data",36);b.writeUInt32LE(samples.length*2,40);samples.forEach((s,i)=>b.writeInt16LE(s,44+i*2));
 return b.buffer.slice(b.byteOffset,b.byteOffset+b.byteLength);
}
let out=waveformFromWav(wav([0,16384,-32768,8192]),4);
assert.deepEqual(out.bars,[0,0.5,1,0.25]);assert.equal(out.duration,4/8000);
assert.deepEqual(waveformFromWav(wav([0,0,0,0]),4).bars,[0,0,0,0]);
assert.equal(waveformFromWav(new ArrayBuffer(8)),null);
assert.equal(waveformFromWav(wav([0,1,2,3]).slice(0,46)),null);
"""
        r = subprocess.run(["node", "-"], input=STUDIO_WAVEFORM_JS+check, text=True,
                           encoding="utf-8", capture_output=True, timeout=20)
        self.assertEqual(r.returncode, 0, r.stderr)

if __name__ == "__main__": unittest.main()
