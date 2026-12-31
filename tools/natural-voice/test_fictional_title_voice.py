"""Original, reproducible regression cases for fictional audiobook casting.
These are development regressions, not a representative blind accuracy estimate.
"""
import http.client
import json
import threading
import unittest
from unittest.mock import patch
import three_voice as tv
from bridge import BridgeServer
from test_three_voice import target,wav
from test_three_palette_bridge import System

CASES=[["猪妖说道：“山门已经开了。”","male"],["蛇妖低声道：“先去看看。”","male"],["女猪妖笑道：“这边请。”","female"],["女蛇妖问道：“你找谁？”","female"],["女妖说：“风大了。”","female"],["男猪妖说道：“我们走吧。”","male"],["蛇妖抬起头，她说道：“等我。”","female"],["猪妖对众妖说：“先别乱走。”","male"],["商人对猪妖说：“别急。”","narrator"],["猪妖同伴说：“走吧。”","narrator"],["猪妖的女儿说：“下雨啦。”","female"],["猪妖说道：“等一等。”女店主答道。","narrator"],["刑天勇士说道：“守住这扇门。”","male"],["赵将军沉声道：“马上出发。”","male"],["女将回答：“我在这里。”","female"],["妖后说道：“灯不要熄。”","female"],["女刑天勇士说道：“远处有灯。”","female"],["刑天女勇士说道：“远处有灯。”","female"],["她就是刑天勇士。刑天勇士说道：“走吧。”","female"],["李明说道：“开门。”","narrator"],["那位司机说道：“往前走。”","narrator"],["她是勇士。另一位勇士说道：“等等。”","male"],["女妖站在树下，听见猪妖说道：“快跑。”","narrator"],["两只猪妖问：“在哪？”","narrator"],["女妖指着墙上的字：“通行禁止。”","narrator"],["女将军的副官说：“快来。”","narrator"],["猪妖收起背上的包袱，嚷道：“今晚就在这儿歇脚！”","male"],["蛇妖盘在断桥的石柱上，低声说道：“这个洞口不能再进了。”","male"],["男蛇妖朝着河对岸的女渔民喊：“这条船要沉了！”","male"],["刑天勇士拄着旗杆，向众人喝道：“把伤员带回营地！”","male"],["守城武将放下茶碗，说：“城门明早才开。”","male"],["女武将把头盔交给侍从，答道：“稍后我亲自查验。”","female"],["母猪妖领着幼崽绕开石阶，嘱咐道：“别踩那块松动的石头。”","female"],["一名蛇妖女子摘下斗笠，轻声说道：“我是来找人的。”","female"],["卧室里的女子突然站了起来。她朝窗口叫道：“等等，我还有话说。”","female"],["几名女侍卫迎着刑天勇士走来。刑天勇士点头道：“你们来得正好。”","male"],["老将军退回帐篷后，来历不明的使者开口道：“文书已送到了。”","narrator"],["女侠接住从城楼抛来的东西，身后忽然有人喊：“当心脚下！”","narrator"],["猪妖与女道士同时张口，齐声喊道：“快趴下！”","narrator"],["蛇妖看向一张石碑，上面刻着：“入此山者不得带火种。”","narrator"],["武将藏起破损的护符，暗自想道：“但愿没人察觉。”","narrator"],["女妖穿着戏里的男将军服，在彩排中按台本念道：“吾领命而来！”","narrator"],["黑匣子里的旧录音响了起来：“所有出口即将关闭。” 守在一旁的男役卒默不作声。","narrator"],["“别再往里走了。”一位老妇人放下竹篓，朝赶路的客人提醒道。","female"],["女药师正整理草药，男蛇妖却指着伤口询问：“这药能止血吗？”","male"],["一位自称姑娘却被同行者称作男性的陌生旅客独自开口：“我想借一间客房。”","narrator"],["山洞里水声渐歇，妖怪扶着石柱朝来人喊道：“把那盏灯留下。”","male"],["武将将折断的箭扔下城楼，回头吩咐：“让守夜的人先去歇息。”","male"],["勇士走过积雪覆盖的石桥，向身后的队伍招呼：“前面有避风的地方。”","male"],["女妖伏在老槐树的枝桠间，听见脚步便低声说：“别惊动树下的鹿。”","female"],["女武将卷起地图，对传令兵说道：“从小路绕过山口。”","female"],["姑娘捧着刚熬好的药站在廊下，她的哥哥接过碗，轻轻吹散热气，才开口：“把窗子打开一点。”","male"],["“还剩最后一盏。”掌灯的老奶奶将空油壶递给少年，说完便坐回藤椅。","female"],["勇士捡起剑旁的旧木牌，牌面刻着：“过此门者须留姓名。”","narrator"],["武将凝望对岸的火光，心想：“也许明日就能回家。”最终仍然一言未发。","narrator"],["女妖披着戏服扮演老国王，照着剧本念道：“把失落的王冠还给我。”","narrator"],["渡口来了几名旅客，有人隔着浓雾问：“今日还能过江吗？”没人辨认出声音的主人。","narrator"],["卫兵认定刚才开口的是队里的年轻男子，可同行者坚称发言的是那名女子。两人只记得一句：“不要碰那只木箱。”","narrator"],["炉膛里的火星跳了一下，盘踞在古井边的妖怪拄着竹杖说道：“把最后一捆柴留在这里。”","male"],["“天亮再走。”那名武将将佩刀放回鞘里，向准备启程的士兵补了一句。","male"],["勇士从坍塌的山道里爬出来，掸了掸肩上的尘土，对向导喊：“这一侧的绳索还结实！”","male"],["女勇士在满是雾气的栈桥上反复试探着脚下的木板，最后提醒众人：“一个一个跟上来。”","female"],["守关的武将原是老寨主的女儿。刚换完岗，她便把竹筒交给信使，郑重说道：“别让这封信沾水。”","female"],["女医师把药囊递给铁匠，铁匠的父亲却抢先接过，翻看许久才问：“这种草叶要煎几回？”","male"],["风一吹，灯罩便晃动得厉害。“再往左挪些。”坐在梯子下方的年轻姑娘抬手指向墙角，隔着窗框提醒正在修灯的人。","female"],["妖怪把卷轴摊开，那上面用褪色的朱砂写着：“日落之前不得越过石门。”","narrator"],["女武将望着营外的车辙，忽然在心底冒出一句：“这可能是个圈套。”但她始终没有张口。","narrator"],["勇士接到一段戏中女子的台词，登台时刻意换了口吻念道：“别把我的伞带走。”","narrator"],["众旅人挤在驿站屋檐下，一阵雷声过后有人问：“雨到底何时才停？”说话人的脸被伞挡住了。","narrator"],["有人说这句是船上的白发老太太喊的，另一位目击者却坚称是卖鱼的年轻男人所说。双方复述的内容只有：“船缆已经松了。”","narrator"]]

class FictionalCastingTests(unittest.TestCase):
    def test_development_cases(self):
        for text,expected in CASES:
            with self.subTest(text=text):
                self.assertEqual(target(text),{expected})

    def test_provenance_not_factual_gender_and_precedence(self):
        self.assertEqual(tv.route_detail("猪妖说道：",""),("male","heuristic_fictional_title"))
        self.assertEqual(tv.route_detail("刑天勇士说道：",""),("male","heuristic_fictional_title"))
        self.assertEqual(tv.route_detail("女蛇妖说道：",""),("female","explicit_or_context"))
        self.assertEqual(tv.route_detail("猪妖说道：","",{"female"}),("female","explicit_or_context"))
        self.assertEqual(tv.route_detail("男猪妖说道：","",{"female"}),("narrator","conflicting_evidence"))
        self.assertEqual(tv.route_detail("录音里的猪妖说道：","")[0],"narrator")
        self.assertEqual(tv.route_detail("普通客人问道：","")[0],"narrator")
        span="离那扇窗远一点。"
        parts=tv.plan(span,'那名刑天勇士说道：“','”远处风起。')
        self.assertEqual(parts,[("male",span)])

    def test_real_bridge_routing_with_selected_voice_ids(self):
        # Exercise the actual HTTP protocol/semantic route with a fixture
        # palette; no heavy inference or actual model launch occurs.
        class FixturePalette:
            narrators=("system","qwen","cosy")
            casts=("system","qwen","cosy","mixed")
            profiles={}
            profiles_ready=True
            def __init__(self):self.calls=[];self.lookups=[]
            def try_piece(self,role,engine,text,rate,pitch,voice_id=None):
                self.calls.append((role,engine,text,voice_id));return wav(2400,24000)
            def lookup_piece(self,role,engine,text,rate,pitch,voice_id=None):
                self.lookups.append((role,engine,text,voice_id));return wav(2400,24000)
            def piece_status(self,*args,**kwargs):return "ready",0
            def close(self):pass
        palette=FixturePalette();worker=System()
        server=BridgeServer(("127.0.0.1",0),{"id":"1"*32,"key":"0123456789ABCDEF"},worker,palette=palette)
        t=threading.Thread(target=server.serve_forever,daemon=True);t.start()
        def request(path,body=None):
            c=http.client.HTTPConnection("127.0.0.1",server.server_port,timeout=3)
            try:
                c.request("POST" if body is not None else "GET",path,json.dumps(body).encode() if body is not None else None,
                          {"Authorization":"Bearer 0123456789ABCDEF"})
                r=c.getresponse();return r.status,dict(r.getheaders()),r.read()
            finally:c.close()
        try:
            with patch.object(tv.EVIDENCE,"infer",return_value=()):
                health=json.loads(request("/v1/health")[2])
                self.assertEqual(health["dialogueRulesVersion"],2)
                self.assertTrue(health["voiceProfilesReady"])
                palette.profiles_ready=False
                palette.narrators=("system",);palette.casts=("system",)
                initializing=json.loads(request("/v1/health")[2])
                self.assertFalse(initializing["voiceProfilesReady"])
                self.assertEqual(initializing["threeVoiceProfiles"],{})
                self.assertEqual(initializing["threeVoiceNarrators"],["system"])
                palette.profiles_ready=True
                palette.narrators=("system","qwen","cosy")
                palette.casts=("system","qwen","cosy","mixed")
                text='猪妖道：“我们先走。”女蛇妖答道：“我再等等。”'
                body=dict(text=text,language="zh-CN",threeVoice=True,threeEngines=["qwen","cosy"],threeNarrator="cosy",threeCast="qwen",
                          threeVoices={"qwen":{"male":"Dylan","female":"Vivian"},"cosy":{"narrator":"a-calm"}})
                status,_,data=request("/v1/prepare-three",body)
                self.assertEqual(status,202);self.assertTrue(json.loads(data)["ready"])
                self.assertEqual("".join(x[2] for x in palette.calls),text)
                self.assertIn(("male","qwen",'“我们先走。”',"Dylan"),palette.calls)
                self.assertIn(("female","qwen",'“我再等等。”',"Vivian"),palette.calls)
                status,headers,_=request("/v1/speak",body|{"threeReadyOnly":True})
                self.assertEqual(status,200);self.assertEqual(headers["X-InkReader-Voice-Mode"],"neural")
                self.assertEqual(palette.calls,palette.lookups);self.assertEqual(worker.calls,[])
                palette.calls.clear()
                for text in ('商人对猪妖说：“别急。”','录音里，女蛇妖喊道：“走吧。”'):
                    self.assertEqual(request("/v1/prepare-three",body|{"text":text})[0],202)
                self.assertTrue(palette.calls)
                self.assertTrue(all(call[0]=="narrator" for call in palette.calls))
        finally:
            server.shutdown();server.server_close();t.join(2)

if __name__=="__main__":unittest.main()
