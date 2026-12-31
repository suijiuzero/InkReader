"""Small auditable subject grammar, not a name-to-gender dictionary.
Only consider the subject of a local speech predicate; exclude objects,
possessors, coordinated speakers and quoted content."""
import re
_PROF=r"教授|研究员|乘务员|邮递员|司机|管理员|医师|医生|学徒|警察|警员|侦探|看守|售货员|技术员|工程师|店员|店主|摊主|服务员|护士|老师|同学|队长|船员|裁缝|记者|编辑|厨师|同事|工人|工匠|导游|职员|翻译|向导|巡警|站务员|售票员|旅客|学生|乘客|保安|演员|警官|军官|乐师|领队|运动员"
_F=r"她|母亲|祖母|外祖母|外婆|奶奶|妈妈|阿妈|姨妈|姑姑|姑妈|小姨|阿姨|大姐|姐姐|嫂子|妹妹|女儿|妻子|太太|女士|老太太|老太婆|老妇人|老妇|姑娘|女子|女孩儿?|少女|女人|小姐|女声|女孩子"
_M=r"他|父亲|祖父|外祖父|外公|爷爷|爸爸|阿爸|伯父|伯伯|叔叔|大叔|舅舅|舅父|大哥|哥哥|弟弟|儿子|丈夫|先生|老爷爷|大爷|小伙子?|小子|男子|男孩儿?|少年郎|男人|男声|男孩子"
_HEAD=re.compile(r"(?P<f>女(?:"+_PROF+r")|"+_F+r")|(?P<m>男(?:"+_PROF+r")|"+_M+r")")
_MOD=re.compile(r"^(?:(?:一个|一名|一位|那名|这名|那位|这位|那个|这个|一旁|旁边|门外|门口|眼前|年轻|年迈|年长|年幼|年老|高大|矮小|高个子|矮个子|年青|瘦高|白发|那|这|小|老|方才|此时|这时|随后|接着|于是|只见|只听|原来|但|而|便|又|却)\s*)*")
_OBJ=re.compile(r"向着|转向|朝着|看向|望向|瞥向|盯着|朝|向|冲着|冲|给|把|将|对着|对|替|让|拉着|看见|看着|望着|递给")
_REPORT=re.compile(r"(?:解释|招呼|呼唤|叮嘱|吩咐|保证|宣布|建议|催促|催道|嘱咐|应声|补了一句|又补一句|接了一句|添了一句|回答|发问|回应|反问|追问|询问|提醒|答道|问道|说道|喊道|叫道|嚷道|嘀咕|应道|接话|补充道|笑道|轻声道|低声道|开口|说|谈道|喊|叫|问|答)(?:(?:了)?(?:一声|一句)|大家|众人|大伙|道)?")
_CROWD=re.compile(r"两人|二人|异口同声|七嘴八舌|一齐|齐声|同时开口|一起说")
_NOT=re.compile(r"没说|没问|没有|未曾|并未|原本要|正要|还没|本想|不像|以为|不知|不清楚|猜想|仿佛|像是|好像|似乎|可能是|冒充|转达|转告|代读|背台词")
def actor(clause):
    s=clause.strip(" ，,。！？；：:")
    # Only inspect a grammatical subject at the beginning, or a head immediately
    # following a possessive/location modifier (e.g. 站在前面的乘务员).
    if not s or _CROWD.search(s) or _NOT.search(s):return None
    subject=_OBJ.split(s,1)[0]
    if len(subject)>80:return None
    candidates=[]
    for offset in (0,*[m.end() for m in re.finditer("的",subject[:26])]):
        original=subject[offset:]
        # Do not greedily consume gender-bearing words in a compound such as
        # 一位老妇人 / 一位小伙子: use the shortest valid modifier prefix.
        tagged=next(((original[j:],_HEAD.match(original[j:])) for j in range(min(len(original),26)+1)
                     if _MOD.fullmatch(original[:j]) and _HEAD.match(original[j:])),None)
        if tagged is None:continue
        tail,m=tagged
        rest=tail[m.end():]
        if rest.startswith(("的","们","們","和","与","跟","俩","二人","两人","或者")):continue
        # If the next token is an unknown noun after a pronoun, do not use its possessor.
        if m.group() in ("他","她") and rest and not re.match(r"(?:说|答|问|喊|叫|笑|道|解释|提醒|回应|开口|低声|轻声|压低|接着|随后|便|又|皱|点头|摇头|把|将|抬|低头|回头|站|放|走|看|听|补充|回答|转身|取|伸手|从|把|对|朝|向|在|用)",rest):continue
        candidates.append("female" if m.lastgroup=="f" else "male")
    return candidates[0] if len(set(candidates))==1 else None
_ADJUNCT=re.compile(r"^(?:(?:随后|接着|然后|于是|便|又|才|终于|仍然|先|再|轻声|低声|小声|高声|大声|缓缓|轻轻|平静地|冷冷地|急忙|连忙|笑着|喘着气|抬起头|抬头|回头|压低声音|提高声音|面向众人|(?:对|向|朝)(?:着)?(?:他|她|我|众人|大家|大伙|来人)|(?:用|拿起|拿着)(?:话筒|麦克风|扩音器|对讲机|手机|电话)))*$")
_DIRECTED_ADJUNCT=re.compile(r"^(?:(?:随后|接着|于是|便|又|才|低声|轻声|大声|小声))*?(?:对|向|朝)(?:着)?(?:[^，。！？；：:\n]{1,14}的)?(?:他|她|我|众人|大家|大伙|来人|客人|行人|旅客|队伍|传令兵|侍从|侍卫|守卫|士兵|将士|役卒|门客|同伴|伙伴|向导|信使)$")
_ACTION_ADJUNCT=re.compile(r"^(?:(?:随后|接着|然后|于是|终于|便|又|才|仍|慢慢|轻轻|缓缓|微微|默默|淡淡|低头|回头|抬头|轻声|小声|低声|笑着|喘着气))*?(?:吹|放|拿|收|抬|低|回|转|站|坐|蹲|走|跑|躲|退|拄|盘|伏|卷|摘|领|抱|捧|提|举|挥|拍|扔|握|看|望|瞥|点|摇|叹|擦|抚|摸|捡|拾|藏|扶|伸|抓|拉|推|拖|挪|靠|翻看|翻|掸|拭|擦|试探|探|沿|理|整理|爬|攀|卷|摘|领|搁|锁|打开|关上)[^，。！？；：:\n]{0,40}$")
_SPEECH_ADVERBS=re.compile(r"^(?:最后|郑重|郑重地|认真|认真地|严肃|严肃地|镇定|谨慎|焦急|迟疑|坚定|无奈|急切|终于|才|便|就|随后|低声|轻声|小声|大声)*$")
_SENSORY_ADJUNCT=re.compile(r"^(?:听见|听到)(?:脚步声?|门铃|铃声|响动|动静|门响|声响|敲门声?)(?:便|就|才|于是)?(?:低声|轻声|小声|大声)?$")
_LOCATION_ADJUNCT=re.compile(r"^(?:隔着|靠着)(?:窗框|窗户|门|门板|墙|河岸|栅栏|薄雾|门帘|玻璃|帘子|围墙)(?:低声|轻声|小声)?$")
def _is_adjunct(clause):return bool(_ADJUNCT.fullmatch(clause) or _DIRECTED_ADJUNCT.fullmatch(clause) or _ACTION_ADJUNCT.fullmatch(clause) or _SPEECH_ADVERBS.fullmatch(clause) or _SENSORY_ADJUNCT.fullmatch(clause) or _LOCATION_ADJUNCT.fullmatch(clause))
def _previous_subject(clauses,parse):
    for clause in reversed(clauses[-4:]):
        parsed=parse(clause)
        if parsed:return parsed
        if not _is_adjunct(clause):break
    return None
_NEUTRAL=re.compile(r"^(?:(?:最后|随后|这时|此时|终于|轮到|接着|门口的|那名|一名|那位|这位|当班的|值班的|新来的|[他她]的))*("+_PROF+r"|司机|老板|陌生人|客人|工作人员|说话的人|另一个人|另一人)")
def blocks_inheritance(left,right):
    """A new, ungendered reporting subject cannot inherit the previous speaker's sex."""
    pre=re.split(r"[。！？；\n，,：:]",left.rstrip(" ：:，,\n")[-120:])[-1].strip()
    post=re.split(r"[。！？；\n，,：:]",right[:90].lstrip(" ，,"))[0].strip()
    for phrase in (pre,post):
        m=_NEUTRAL.match(phrase)
        if m and _REPORT.search(phrase[m.end():]):return True
    return False
def candidates(left,right):
    pre=re.split(r"[。！？；\n：:]",left.rstrip("：: ，,\n")[-130:])[-1]
    post=re.split(r"[。！？；\n：:]",right[:85].lstrip(" ，,"))[0]
    out=set()
    for line,mode in [(pre,"pre"),(post,"post")]:
        if not line or _CROWD.search(line) or _NOT.search(line):continue
        if mode=="pre":
            # A following speech verb is essential. Actions alone do not prove that someone talked.
            hits=list(_REPORT.finditer(line))
            if not hits or hits[-1].end()!=len(line):continue
            clauses=re.split("[，,]",line[:hits[-1].start()])
            x=_previous_subject(clauses,actor)
        else:
            clauses=re.split("[，,]",line);h=_REPORT.search(clauses[0])
            x=actor(clauses[0][:h.start()]) if h and h.start()<38 else None
            if x is None and not h and len(clauses)>1:
                h=_REPORT.search(clauses[1])
                if h and _is_adjunct(clauses[1][:h.start()]):x=actor(clauses[0])
        if x:out.add(x)
    return out

# A configurable-style lexicon for fictional audiobook casting, not a name
# dictionary or an assertion of factual gender. Only a local speech SUBJECT
# can trigger this preference. Ordinary unnamed people remain unknown.
_CREATURES = ("猪","蛇","狐","狼","虎","豹","熊","狗","犬","猫","牛","羊","鹿","兔","鼠","猴","猿","马","鸡","鸟","鹰","鸦","鹤","龟","鱼","鲤","龙","蛟","蟒","鳄","蜥蜴","蜘蛛","蝎","蝎子","蜈蚣","蟾蜍","蛤蟆","蟹","虾","豺","树","花","草","木","石","山","水","火","风","骨")
_FICTIONAL_DEFAULT_MALE = ({"妖怪","妖精","妖王","妖将","妖灵","妖","小妖","大妖","老妖",
    "勇士","战士","骑士","武士","剑士","剑客","刀客","侠客","侠士","斗士","武将","将军","大将军",
    "战将","猛将","天将","大将","将领","统帅","武者","武圣","战神","剑圣","英雄","修士","术士","法师","仙尊","魔尊","魔王","魔将","龙王"} |
    {creature + "妖" for creature in _CREATURES})
_FICTIONAL_EXPLICIT = {**{x:"female" for x in ("女将","女侠","女修","妖后","妖女","魔后","魔女","圣女","女皇","女王","王后","皇后","公主")},
                     **{x:"male" for x in ("男将","王子","皇子")}}
_TITLE_NAMES=sorted(_FICTIONAL_DEFAULT_MALE|set(_FICTIONAL_EXPLICIT),key=lambda x:(-len(x),x))
_TITLE_TERM="|".join(_TITLE_NAMES)
_TITLE_HEAD=re.compile(r"(?P<outersex>女|男|雌|雄|母|公)?(?P<prefix>[一-龥]{0,4}?)(?P<innersex>女|男|雌|雄|母|公)?(?P<name>"+_TITLE_TERM+")")
_TITLE_BAD_PREFIX=re.compile(r"的|和|与|跟|把|将|对|朝|向|给|替|让|叫|喊|问|说|见|听|看|望|请|派|寻找|找|辱|骂|称|名叫|有人|别人|另一个|另一只|另一位|另一名|一群|众|各位|两|三只|几只|数只|们|扮|假|像|是")
_TITLE_MOD=re.compile(r"^(?:(?:另一只|另一头|另一位|另一名|另一个|另个|一只|那个|这只|那只|一头|这头|那头|一位|这位|那位|一名|这名|那名|一个|这个|某位|某个|年轻的|年迈的|高大的|矮小的|方才|此时|这时|随后|接着|终于|于是|只见|只听|原来|门口的|旁边的|那|这)\s*)*")
_TITLE_NONINDIVIDUAL=re.compile(r"两只|二只|三只|数只|几只|两头|二妖|群妖|一群|众妖|诸妖|妖族|妖群|妖们|妖怪们|众勇士|诸将|众将|一起|齐声|同时|异口同声")
_TITLE_TAIL=re.compile(r"^(?:随后|接着|然后|终于|最后|于是|才|再|仍|就|便|又|却|但|反而|忽|突然|低声|轻声|小声|大声|高声|冷冷|淡淡|冷声|沉声|微微|徐徐|不耐烦地|不紧不慢地|慢悠悠地|低低|轻轻|在|立|反复|试探|盘|伏|卧|潜|飞|跃|扑|缠|蜷|攀|拄|抱|背|扶|抚|拖|扛|摘|领|卷|捧|提|举|藏|拾|捡|扔|咧嘴|摇头|点头|叹气|哼|笑|喊|吼|喝|抬|低|回|转|站|蹲|坐|走|跑|退|靠|挪|抖|甩|伸|收|抓|拍|跺|摆|指|看|望|瞪|皱|挠|握|挥|见|闻|听|停|拿|放|打开|合上|张|吐|拱|扭|俯|仰|露|眯|瞥|打量|侧|沉默|扬|蹭|搓|舔|咳|压低|提高|用|从)")
_TITLE_OBJ=re.compile(_OBJ.pattern.replace("把|将|","把|(?<![武女男猛战天魔妖大少])将(?!军|领)|"))
_TITLE_REPORT=re.compile(r"(?:"+_REPORT.pattern+r"|吼道|喝道|怒道|嘶声道|冷声道|冷哼道|沉声道|嗤笑道|怒喝|(?<![街河山水古管隧轨栈通跑步])道)")


def _title_match(tail):
    # Strip ordinary deictic/quantifier modifiers first so a real label can
    # include a short fictional name, e.g. 刑天勇士, 九尾狐妖 or 赵将军.
    mod=_TITLE_MOD.match(tail).end()
    for candidate in (tail[mod:],tail) if mod else (tail,):
        m=_TITLE_HEAD.match(candidate)
        if not m:continue
        if m["prefix"] and _TITLE_BAD_PREFIX.search(m["prefix"]):continue
        rest=candidate[m.end():].strip()
        suffix=re.match(r"女子|姑娘|少女|女郎|女人|女性|雌性|男子|少年|男人|男性|雄性",rest)
        markers={g for g in (m["outersex"],m["innersex"]) if g}
        if suffix:
            markers.add("女" if suffix.group() in ("女子","姑娘","少女","女郎","女人","女性","雌性") else "男")
            rest=rest[suffix.end():].strip()
        if rest and not _TITLE_TAIL.match(rest):continue
        if markers.intersection(("母","公")) and "妖" not in m["name"]:continue
        explicit={ "female" if g in ("女","雌","母") else "male" for g in markers }
        if m["name"] in _FICTIONAL_EXPLICIT:explicit.add(_FICTIONAL_EXPLICIT[m["name"]])
        if len(explicit)>1:return "conflict",m["prefix"]+m["name"]
        return (next(iter(explicit)) if explicit else "heuristic",m["prefix"]+m["name"])
    return None


def title_actor(clause):
    s=clause.strip(" ，,。！？；：:")
    if not s or _CROWD.search(s) or _NOT.search(s):return None
    subject=_TITLE_OBJ.split(s,1)[0]
    if len(subject)>80 or _TITLE_NONINDIVIDUAL.search(subject):return None
    found=set()
    for offset in (0,*[m.end() for m in re.finditer("的",subject[:26])]):
        parsed=_title_match(subject[offset:])
        if parsed:found.add(parsed)
    # A possessive or unknown compound cannot stand in for its possessor.
    if len(found)==1:return next(iter(found))
    if {r for r,_ in found}>={"female","male"}:return "conflict",""
    return None


def _immediate_context_gender(left,label):
    # An immediate explicit copula with the same exact title is a reliable
    # local pronoun link, unlike a pronoun somewhere earlier in the chapter.
    sentences=re.split(r"[。！？；\n]",left.rstrip("：: ，,\n"))
    if len(sentences)<2:return None
    if re.search(r"另一|另个|另外",sentences[-1]):return None
    prior=sentences[-2].strip()
    m=re.fullmatch(r"(她|他)(?:正是|就是|是)(?:那只|这只|那位|这位|一位|一只|一个)?"+re.escape(label),prior)
    return ("female" if m[1]=="她" else "male") if m else None


def fictional_title_evidence(left,right):
    """Explicit genders and a separate default-voice preference flag."""
    pre=re.split(r"[。！？；\n：:]",left.rstrip("：: ，,\n")[-130:])[-1]
    post=re.split(r"[。！？；\n：:]",right[:85].lstrip(" ，,"))[0]
    found=set()
    for line,mode in ((pre,"pre"),(post,"post")):
        if not line or _CROWD.search(line) or _NOT.search(line):continue
        if mode=="pre":
            hits=list(_TITLE_REPORT.finditer(line))
            if not hits or hits[-1].end()!=len(line):continue
            clauses=re.split("[，,]",line[:hits[-1].start()])
            parsed=_previous_subject(clauses,title_actor)
        else:
            clauses=re.split("[，,]",line)
            h=_TITLE_REPORT.search(clauses[0])
            parsed=title_actor(clauses[0][:h.start()]) if h and h.start()<38 else None
            if parsed is None and not h and len(clauses)>1:
                h=_TITLE_REPORT.search(clauses[1])
                if h and _is_adjunct(clauses[1][:h.start()]):parsed=title_actor(clauses[0])
        if parsed:
            role,label=parsed
            if role=="conflict":found.update(("female","male"))
            elif role=="heuristic" and mode=="pre":
                found.add(_immediate_context_gender(left,label) or role)
            else:found.add(role)
    return found.intersection(("female","male")), "heuristic" in found
