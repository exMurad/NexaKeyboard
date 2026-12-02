package com.murad.nexakeyboard

/**
 * Small built-in suggestion lists for the first version.
 * A later version can grow these into a real dictionary.
 *
 * v2.7.12 (৫) — বানান-সংশোধন (fuzzy ম্যাচিং): আগে শুধু
 * prefix-মিল ছিল বলে ভুল বানানে ("Besy", "scs") কিছুই
 * আসত না। এখন prefix-মিল কম/শূন্য হলে edit-distance
 * ম্যাচও দেখায়: "Besy" → "Best", "scs" → "school"।
 * ট্যাপে চলতি শব্দের জায়গায় সাজেশন বসে (আগের
 * onSuggestionClicked আচরণ)। ডিকশনারি এক্সপ্যানশনের
 * প্রায়োরিটি (প্রথম স্লট) অক্ষত — সেটা ইঞ্জিনের বাইরে
 * updateSuggestions()-এ ঠিক হয়।
 */
object SuggestionEngine {

    // v2.7.18 (৭) — শব্দতালিকা বড় করা হলো: ইংরেজি
    // ~২০০০, বাংলা ~৬০০ শব্দ — ১-২ অক্ষর লিখলেই ৩টা
    // সাজেশন আসে। "upload" আর "everyday" তালিকায় আছে।

    private val banglaWords = listOf(
        "আমি", "আমরা", "তুমি", "তোমার", "আমার", "ভালো", "ভালোবাসা", "ধন্যবাদ",
        "আসসালামু", "আলাইকুম", "কেমন", "আছো", "আছি", "আজ", "কাল", "দোকান",
        "টাকা", "কাজ", "খবর", "বাড়ি", "মা", "বাবা", "সাকিন", "মুরাদ",
        "বাংলা", "বাংলাদেশ", "ঢাকা", "ওষুধ", "ফার্মেসি", "ছয়গাঁও", "আসবো", "যাবো",
        "করবো", "খাবো", "ঘুম", "সকাল", "রাত", "দুপুর", "বন্ধু", "পরিবার",
        "সুখী", "সুস্থ", "আল্লাহ", "ইনশাআল্লাহ", "ঠিক", "আছে", "নেই", "কী",
        "কেন", "কোথায়", "কখন", "কিভাবে", "অনেক", "একটু", "আরও", "নতুন",
        "পুরনো", "বড়", "ছোট", "সবসময়", "সবাই", "সবকিছু", "সবখানে", "কখনো",
        "কখনোই", "কোনো", "কোনোদিন", "যেকোনো", "যেখানে", "সেখানে", "এখানে", "ওখানে",
        "এখন", "তখন", "আজকে", "কালকে", "পরশু", "গতকাল", "আগামী", "আগামীকাল",
        "সকালে", "বিকেলে", "সন্ধ্যায়", "রাতে", "দুপুরে", "ভোরে", "দেবো", "নেবো",
        "বলবো", "শুনবো", "দেখবো", "লিখবো", "পড়বো", "বসবো", "দাঁড়াবো", "চলবো",
        "ঘুমাবো", "উঠবো", "যাচ্ছি", "আসছি", "করছি", "খাচ্ছি", "দিচ্ছি", "নিচ্ছি",
        "বলছি", "শুনছি", "দেখছি", "লিখছি", "পড়ছি", "বসছি", "চলছি", "ঘুমাচ্ছি",
        "উঠছি", "গিয়েছি", "এসেছি", "করেছি", "খেয়েছি", "দিয়েছি", "নিয়েছি", "বলেছি",
        "শুনেছি", "দেখেছি", "লিখেছি", "পড়েছি", "বসেছি", "চলেছি", "ঘুমিয়েছি", "উঠেছি",
        "যাই", "আসি", "করি", "খাই", "দিই", "নিই", "বলি", "শুনি",
        "দেখি", "লিখি", "পড়ি", "বসি", "চলি", "ঘুমাই", "উঠি", "যাও",
        "আসো", "করো", "খাও", "দাও", "নাও", "বলো", "শোনো", "দেখো",
        "লেখো", "পড়ো", "বসো", "চলো", "ঘুমাও", "ওঠো", "যাবেন", "আসবেন",
        "করবেন", "খাবেন", "দেবেন", "নেবেন", "বলবেন", "শুনবেন", "দেখবেন", "লিখবেন",
        "পড়বেন", "যেতে", "চাই", "আসতে", "করতে", "খেতে", "দিতে", "নিতে",
        "বলতে", "শুনতে", "দেখতে", "লিখতে", "পড়তে", "বসতে", "ঘুমাতে", "উঠতে",
        "ভাই", "বোন", "ছেলে", "মেয়ে", "স্বামী", "স্ত্রী", "সন্তান", "শিশু",
        "প্রতিবেশী", "শিক্ষক", "ছাত্র", "ছাত্রী", "ডাক্তার", "নার্স", "রোগী", "দোকানদার",
        "গ্রাহক", "ক্রেতা", "বিক্রেতা", "কর্মচারী", "মালিক", "বাজার", "হাট", "রাস্তা",
        "গাড়ি", "বাস", "ট্রেন", "নৌকা", "লঞ্চ", "স্টিমার", "বিমান", "মোটরসাইকেল",
        "সাইকেল", "রিকশা", "ভ্যান", "অটো", "ঘর", "দরজা", "জানালা", "টেবিল",
        "চেয়ার", "বিছানা", "আলমারি", "ফ্রিজ", "টিভি", "মোবাইল", "ফোন", "কম্পিউটার",
        "ল্যাপটপ", "চার্জার", "ব্যাটারি", "ভাত", "ডাল", "মাছ", "মাংস", "ডিম",
        "দুধ", "চা", "কফি", "চিনি", "লবণ", "তেল", "মসলা", "সবজি",
        "আলু", "পেঁয়াজ", "রসুন", "আদা", "মরিচ", "হলুদ", "ধনে", "জিরা",
        "ফল", "আম", "কলা", "আপেল", "কমলা", "আঙুর", "পেঁপে", "লিচু",
        "কাঁঠাল", "নারকেল", "ট্যাবলেট", "ক্যাপসুল", "সিরাপ", "ইনজেকশন", "ড্রপ", "ক্রিম",
        "মলম", "ব্যান্ডেজ", "তুলা", "স্যালাইন", "অক্সিজেন", "ভিটামিন", "অ্যান্টিবায়োটিক", "প্যারাসিটামল",
        "জ্বর", "সর্দি", "কাশি", "ব্যথা", "মাথাব্যথা", "পেটব্যথা", "গলাব্যথা", "ডায়রিয়া",
        "আমাশয়", "বমি", "ডায়াবেটিস", "প্রেশার", "অ্যালার্জি", "চুলকানি", "খুশকি", "পয়সা",
        "বাকি", "ধার", "ঋণ", "সুদ", "লাভ", "ক্ষতি", "দাম", "কম",
        "বেশি", "সস্তা", "দামি", "ফ্রি", "ছাড়", "অফার", "বিকেল", "সন্ধ্যা",
        "ভোর", "মধ্যরাত", "সপ্তাহ", "মাস", "বছর", "দিন", "ঘণ্টা", "মিনিট",
        "সেকেন্ড", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার", "রবিবার",
        "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই", "আগস্ট",
        "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর", "লাল", "নীল", "সবুজ", "সাদা",
        "কালো", "গোলাপি", "বেগুনি", "বাদামি", "ধূসর", "সোনালি", "রূপালি", "খারাপ",
        "সুন্দর", "কুৎসিত", "লম্বা", "খাটো", "মোটা", "চিকন", "ভারী", "হালকা",
        "গরম", "ঠান্ডা", "নরম", "শক্ত", "মিষ্টি", "টক", "ঝাল", "তেতো",
        "নোনতা", "সুস্বাদু", "দুঃখী", "খুশি", "রাগী", "ক্লান্ত", "অসুস্থ", "তৃপ্ত",
        "বিরক্ত", "চিন্তিত", "ভীত", "সাহসী", "শান্ত", "অস্থির", "ব্যস্ত", "ফাঁকা",
        "ওয়ালাইকুম", "আসসালাম", "আদাব", "নমস্কার", "শুভ", "রাত্রি", "জন্মদিন", "ঈদ",
        "মোবারক", "আপনাকে", "স্বাগতম", "দুঃখিত", "ক্ষমা", "দয়া", "করে", "অনুগ্রহ",
        "আচ্ছা", "হ্যাঁ", "না", "অবশ্যই", "নিশ্চয়ই", "হয়তো", "সম্ভবত", "আসলে",
        "সত্যি", "মিথ্যা", "কত", "কয়টা", "কোনটা", "কার", "সাথে", "জন্য",
        "কীভাবে", "কতটুকু", "আপনি", "সে", "তিনি", "তারা", "এটা", "ওটা",
        "এই", "সেই", "এগুলো", "ওগুলো", "আপনার", "তার", "তাদের", "নিজের",
        "এবং", "অথবা", "কিন্তু", "তবে", "যদি", "তাহলে", "যেহেতু", "কারণ",
        "যাতে", "যদিও", "তবুও", "নইলে", "আরো", "খুব", "অল্প", "সামান্য",
        "প্রায়", "প্রায়ই", "মাঝে", "মাঝেমধ্যে", "প্রতিদিন", "প্রতি", "সপ্তাহে", "মাসে",
        "স্কুল", "কলেজ", "বিশ্ববিদ্যালয়", "মাদ্রাসা", "মসজিদ", "মন্দির", "হাসপাতাল", "ক্লিনিক",
        "থানা", "কোর্ট", "ব্যাংক", "পোস্ট", "অফিস", "রেল", "স্টেশন", "স্ট্যান্ড",
        "বন্দর", "বিমানবন্দর", "পড়াশোনা", "পরীক্ষা", "ফলাফল", "পাস", "ফেল", "ভর্তি",
        "ক্লাস", "বই", "খাতা", "কলম", "পেন্সিল", "ব্যাগ", "জামা", "প্যান্ট",
        "শাড়ি", "পাঞ্জাবি", "শার্ট", "জুতা", "ছাতা", "গান", "নাচ", "সিনেমা",
        "নাটক", "খেলা", "ক্রিকেট", "ফুটবল", "হকি", "ব্যাডমিন্টন", "দাবা", "লুডু",
        "ক্যারাম", "ভ্রমণ", "ঘোরাঘুরি", "ইংরেজি", "হিন্দি", "আরবি", "উর্দু", "ভাষা",
        "লেখা", "পড়া", "কথা", "বলা", "শোনা", "দেখা", "হাসা", "কাঁদা",
        "ঘুমানো", "জাগা", "খাওয়া", "পান", "করা", "হাঁটা", "দৌড়ানো", "বসা",
        "দাঁড়ানো", "শোয়া", "বিশ্রাম", "নেওয়া", "পানি", "আগুন", "মাটি", "আকাশ",
        "বাতাস", "বৃষ্টি", "রোদ", "মেঘ", "চাঁদ", "সূর্য", "নদী", "সাগর",
        "পাহাড়", "বন", "গাছ", "ফুল", "পাতা", "পাখি", "কুকুর", "বিড়াল",
        "গরু", "ছাগল", "মুরগি", "হাঁস", "চট্টগ্রাম", "সিলেট", "খুলনা", "রাজশাহী",
        "বরিশাল", "রংপুর", "ময়মনসিংহ", "কুমিল্লা", "নোয়াখালী", "ফেনী", "গাজীপুর", "নারায়ণগঞ্জ",
        "গ্রাম", "শহর", "দেশ", "বিদেশ", "আলহামদুলিল্লাহ", "মাশাআল্লাহ", "সুবহানআল্লাহ", "আল্লাহু",
        "আকবর", "বিসমিল্লাহ", "জাযাকাল্লাহ", "হাজারি", "সব", "সমস্যা", "আছেন", "করছো",
        "যাচ্ছো", "আসবে", "কতক্ষণ", "ঢেউ", "ঢাল", "ঋতু", "ঋষি", "ঝড়",
        "ঝগড়া", "ঝাঁপ", "ঈশ্বর", "থাকা", "থেকে", "থামা", "থালা"
    )

    private val englishWords = listOf(
        "a", "i", "hello", "thanks", "thank", "you", "good", "morning",
        "please", "ok", "okay", "yes", "no", "today", "tomorrow", "shop",
        "money", "work", "home", "family", "love", "happy", "night", "welcome",
        "sorry", "how", "are", "doing", "well", "fine", "great", "nice",
        "see", "later", "bye", "take", "care", "am", "is", "the",
        "and", "for", "with", "this", "that", "have", "will", "can",
        "from", "about", "what", "when", "where", "why", "much", "more",
        "new", "time", "day", "life", "best", "school", "teacher", "student",
        "book", "read", "write", "speak", "listen", "watch", "play", "game",
        "food", "water", "rice", "tea", "coffee", "market", "price", "buy",
        "sell", "give", "get", "go", "come", "know", "think", "want",
        "need", "like", "help", "call", "phone", "message", "chat", "friend",
        "brother", "sister", "mother", "father", "child", "people", "person", "man",
        "woman", "boy", "girl", "name", "place", "thing", "way", "world",
        "country", "city", "village", "house", "room", "door", "table", "chair",
        "road", "car", "bus", "train", "ticket", "travel", "visit", "meet",
        "talk", "tell", "ask", "answer", "question", "problem", "idea", "plan",
        "start", "end", "open", "close", "yesterday", "week", "month", "year",
        "hour", "minute", "second", "early", "late", "fast", "slow", "easy",
        "hard", "big", "small", "long", "short", "high", "low", "hot",
        "cold", "warm", "cool", "rain", "sun", "moon", "star", "sky",
        "sea", "river", "tree", "flower", "bird", "dog", "cat", "fish",
        "milk", "bread", "fruit", "sugar", "salt", "health", "doctor", "medicine",
        "hospital", "pain", "fever", "cough", "sleep", "dream", "wake", "eat",
        "drink", "cook", "wash", "clean", "dirty", "wear", "dress", "shirt",
        "shoe", "hat", "bag", "key", "lock", "light", "dark", "color",
        "red", "blue", "green", "black", "white", "yellow", "sad", "angry",
        "tired", "busy", "free", "ready", "sure", "right", "wrong", "true",
        "false", "first", "last", "next", "other", "same", "different", "every",
        "each", "all", "some", "any", "many", "few", "little", "most",
        "less", "very", "just", "only", "also", "still", "again", "once",
        "twice", "never", "always", "often", "sometimes", "usually", "maybe", "perhaps",
        "goodbye", "afternoon", "evening", "weekend", "holiday", "birthday", "wedding", "party",
        "music", "song", "dance", "movie", "film", "photo", "picture", "video",
        "news", "story", "letter", "email", "number", "bank", "card", "bill",
        "pay", "cost", "cheap", "rich", "poor", "job", "business", "office",
        "company", "customer", "service", "product", "order", "deliver", "send", "receive",
        "bring", "carry", "hold", "keep", "leave", "stay", "live", "die",
        "born", "grow", "change", "learn", "teach", "study", "class", "lesson",
        "exam", "pass", "fail", "win", "lose", "try", "hope", "wish",
        "hate", "enjoy", "smile", "laugh", "cry", "shout", "quiet", "loud",
        "sound", "voice", "word", "language", "english", "bangla", "bengali", "india",
        "upload", "everyday", "everyone", "everything", "everybody", "everywhere", "become", "begin",
        "build", "catch", "choose", "clear", "count", "create", "cut", "decide",
        "describe", "develop", "do", "does", "done", "draw", "drive", "drop",
        "enter", "explain", "fall", "feel", "fight", "fill", "find", "finish",
        "fly", "follow", "forget", "forgive", "form", "found", "freeze", "happen",
        "has", "hear", "hide", "hurt", "kill", "let", "lie", "look",
        "make", "mean", "move", "must", "pick", "put", "ride", "ring",
        "rise", "run", "say", "set", "shake", "share", "show", "sing",
        "sit", "spend", "stand", "stop", "swim", "throw", "turn", "understand",
        "use", "wait", "walk", "ability", "able", "above", "account", "act",
        "action", "activity", "add", "address", "adult", "advice", "afraid", "after",
        "age", "ago", "agree", "air", "airport", "alcohol", "alive", "allow",
        "almost", "alone", "along", "already", "although", "amaze", "amount", "an",
        "anger", "animal", "another", "anyone", "anything", "apartment", "apple", "apply",
        "area", "argue", "arm", "army", "around", "arrive", "art", "article",
        "artist", "as", "asleep", "aspect", "assess", "assign", "assist", "assume",
        "at", "attack", "attend", "attention", "attitude", "attract", "audience", "author",
        "autumn", "available", "average", "avoid", "awake", "award", "aware", "away",
        "baby", "back", "bad", "balance", "ball", "band", "bar", "base",
        "basic", "bath", "battle", "beach", "bear", "beat", "beautiful", "bed",
        "beer", "before", "behave", "behind", "being", "believe", "bell", "belong",
        "below", "belt", "bend", "benefit", "bet", "better", "between", "beyond",
        "birth", "bit", "bite", "blame", "blank", "blanket", "blind", "block",
        "blood", "blow", "board", "boat", "body", "boil", "bold", "bomb",
        "bond", "bone", "boost", "boot", "border", "borrow", "boss", "both",
        "bother", "bottle", "bottom", "bowl", "box", "brain", "branch", "brave",
        "break", "breath", "breeze", "brick", "bridge", "brief", "bright", "broad",
        "broken", "brown", "brush", "bubble", "budget", "bullet", "bunch", "burn",
        "but", "by", "cable", "cake", "calm", "camera", "camp", "canal",
        "cancer", "candle", "cap", "capital", "career", "careful", "case", "cash",
        "cast", "cause", "celebrate", "cell", "center", "century", "certain", "chain",
        "challenge", "chance", "character", "charge", "charity", "chart", "chase", "check",
        "cheese", "chemical", "chest", "chicken", "chief", "choice", "church", "circle",
        "citizen", "civil", "claim", "clerk", "clever", "click", "client", "climate",
        "clock", "cloth", "cloud", "club", "coach", "coast", "code", "coin",
        "collect", "college", "column", "combine", "comfort", "command", "comment", "common",
        "compare", "compete", "complain", "complete", "complex", "computer", "concert", "condition",
        "conduct", "conference", "confidence", "confirm", "congress", "connect", "consider", "consist",
        "constant", "contact", "contain", "content", "contest", "context", "control", "copy",
        "core", "corner", "correct", "cotton", "couch", "could", "council", "county",
        "couple", "course", "court", "cousin", "cover", "crack", "craft", "crash",
        "crazy", "cream", "credit", "crew", "crime", "crisis", "criteria", "critic",
        "crop", "cross", "crowd", "crucial", "culture", "cup", "cure", "curious",
        "current", "curtain", "curve", "custom", "cute", "cycle", "dad", "daily",
        "damage", "danger", "dare", "data", "date", "daughter", "dawn", "dead",
        "deal", "dear", "death", "debate", "debt", "decade", "decision", "deep",
        "deer", "defeat", "defend", "define", "degree", "delay", "demand", "democracy",
        "dentist", "deny", "depend", "deposit", "desert", "design", "desk", "despite",
        "detail", "detect", "device", "devote", "diagram", "diamond", "diary", "did",
        "diet", "differ", "difficult", "dig", "digital", "dinner", "direct", "disagree",
        "disappear", "disaster", "discount", "discover", "discuss", "disease", "dish", "dismiss",
        "display", "distance", "distant", "distinct", "district", "divide", "document", "dollar",
        "domain", "donate", "double", "doubt", "down", "dozen", "draft", "drag",
        "drama", "drift", "drum", "dry", "duck", "due", "dull", "dump",
        "during", "dust", "duty", "eager", "ear", "earn", "earth", "easily",
        "east", "echo", "economy", "edge", "edit", "educate", "effect", "effort",
        "egg", "either", "elder", "elect", "element", "elephant", "else", "embrace",
        "emerge", "emotion", "employ", "empty", "enemy", "energy", "engage", "engine",
        "enough", "ensure", "entire", "entry", "environment", "episode", "equal", "equip",
        "error", "escape", "especially", "essay", "essential", "establish", "estate", "estimate",
        "even", "event", "evidence", "evil", "exact", "example", "exceed", "except",
        "exchange", "excuse", "exercise", "exist", "expect", "expense", "experience", "experiment",
        "expert", "explode", "export", "expose", "express", "extend", "extra", "eye",
        "face", "fact", "factor", "fair", "faith", "famous", "fancy", "far",
        "farm", "fashion", "fat", "fate", "fault", "fear", "feature", "february",
        "feed", "fellow", "female", "fence", "festival", "fetch", "field", "fierce",
        "fifteen", "figure", "file", "final", "finance", "finger", "fire", "firm",
        "fit", "five", "fix", "flag", "flame", "flash", "flat", "flavor",
        "flee", "flesh", "flight", "float", "flood", "floor", "flour", "flow",
        "flu", "focus", "fog", "fold", "folk", "fool", "foot", "force",
        "forecast", "foreign", "forest", "fork", "formal", "former", "forth", "fortune",
        "forward", "four", "frame", "freedom", "french", "fresh", "frog", "front",
        "frost", "fuel", "full", "fun", "fund", "funny", "fur", "furniture",
        "further", "future", "gain", "gap", "garden", "gas", "gate", "gather",
        "gave", "gear", "gender", "general", "genius", "gentle", "genuine", "gesture",
        "ghost", "giant", "gift", "glad", "glass", "global", "glory", "glove",
        "goal", "goat", "god", "gold", "golf", "gorgeous", "gossip", "govern",
        "grab", "grace", "grade", "grain", "grand", "grant", "grape", "graph",
        "grasp", "grass", "grateful", "grave", "gray", "greet", "grey", "grief",
        "grin", "grip", "grocery", "ground", "group", "growth", "guarantee", "guard",
        "guess", "guest", "guide", "guilty", "guitar", "gun", "guy", "habit",
        "hair", "half", "hall", "hand", "handle", "hang", "harm", "he",
        "head", "heart", "heat", "heaven", "heavy", "hen", "her", "here",
        "hero", "hers", "herself", "hey", "hidden", "hill", "him", "himself",
        "hint", "hire", "his", "history", "hit", "hobby", "hockey", "hole",
        "hollow", "holy", "honest", "honor", "horizon", "horse", "host", "hotel",
        "however", "huge", "human", "humor", "hundred", "hunt", "hurry", "husband",
        "ice", "icon", "ideal", "identify", "ignore", "ill", "image", "imagine",
        "impact", "import", "impose", "improve", "inch", "income", "indeed", "index",
        "indoor", "industry", "infant", "inform", "injury", "inner", "input", "insect",
        "inside", "insist", "inspire", "install", "instance", "instead", "instrument", "insult",
        "intact", "intake", "integer", "intend", "intense", "interest", "internal", "into",
        "invent", "invest", "invite", "involve", "iron", "island", "issue", "it",
        "item", "itself", "jacket", "january", "jazz", "jeans", "jet", "join",
        "joint", "joke", "journal", "journey", "joy", "judge", "juice", "july",
        "jump", "june", "junior", "jury", "kick", "kid", "kind", "king",
        "kiss", "kit", "kitchen", "knee", "knife", "knock", "lab", "label",
        "labor", "lack", "lady", "lake", "lamp", "land", "lap", "large",
        "largely", "launch", "law", "lawn", "layer", "lazy", "lead", "leaf",
        "league", "lean", "least", "leather", "lecture", "left", "leg", "legal",
        "lemon", "lend", "length", "lens", "level", "library", "license", "lift",
        "likely", "limb", "limit", "line", "link", "lion", "lip", "liquid",
        "list", "load", "loan", "local", "locate", "log", "logic", "lonely",
        "loose", "lord", "loss", "lost", "lot", "lovely", "lover", "luck",
        "luggage", "lunch", "lung", "machine", "mad", "magazine", "magic", "mail",
        "main", "major", "male", "mall", "manage", "manner", "map", "march",
        "margin", "mark", "marriage", "married", "marry", "mask", "mass", "master",
        "match", "mate", "math", "matter", "may", "mayor", "meal", "measure",
        "meat", "media", "member", "memory", "men", "mental", "mention", "menu",
        "mercy", "mere", "mess", "metal", "meter", "method", "middle", "might",
        "mild", "mile", "mill", "mind", "mine", "minor", "mirror", "miss",
        "mistake", "mix", "mode", "model", "modern", "modest", "moment", "monitor",
        "monkey", "moral", "motion", "motor", "mount", "mouse", "mouth", "multiple",
        "murder", "muscle", "museum", "mutual", "my", "myself", "mystery", "myth",
        "nail", "narrow", "nation", "native", "natural", "nature", "near", "nearly",
        "neck", "needle", "negative", "neighbor", "neither", "nerve", "net", "network",
        "neutral", "nine", "noble", "nod", "noise", "none", "noon", "nor",
        "normal", "north", "nose", "note", "nothing", "notice", "notion", "novel",
        "now", "nurse", "nut", "object", "obtain", "obvious", "occasion", "occupy",
        "occur", "ocean", "odd", "off", "offer", "oh", "oil", "old",
        "olympic", "on", "one", "onion", "opera", "opinion", "oppose", "opposite",
        "option", "or", "orange", "orbit", "ordinary", "organ", "origin", "ought",
        "our", "out", "outcome", "outer", "outside", "oven", "over", "owe",
        "own", "owner", "pace", "pack", "page", "paint", "pair", "palace",
        "pale", "pan", "panel", "panic", "paper", "parade", "parent", "park",
        "part", "past", "path", "patient", "pattern", "pause", "peace", "peak",
        "peanut", "pear", "pen", "pencil", "pepper", "per", "perfect", "perform",
        "period", "permanent", "permit", "pet", "phase", "phrase", "physical", "piano",
        "picnic", "piece", "pig", "pill", "pilot", "pin", "pink", "pipe",
        "pitch", "pity", "plain", "plane", "planet", "plant", "plastic", "plate",
        "pleasant", "pleasure", "plenty", "plot", "plus", "pocket", "poem", "poet",
        "point", "polar", "police", "policy", "polish", "polite", "pond", "pool",
        "pop", "popular", "port", "pose", "position", "positive", "possess", "possible",
        "post", "pot", "potato", "potential", "pound", "pour", "powder", "power",
        "praise", "pray", "precise", "predict", "prefer", "prepare", "present", "press",
        "pressure", "pretty", "prevent", "previous", "pride", "priest", "primary", "prime",
        "prince", "print", "prior", "prison", "private", "prize", "probable", "process",
        "produce", "profile", "profit", "program", "project", "promise", "prompt", "proof",
        "proper", "property", "propose", "protect", "proud", "prove", "provide", "public",
        "pull", "pulse", "pump", "punch", "punish", "pupil", "pure", "purple",
        "purpose", "pursue", "push", "puzzle", "quality", "queen", "quick", "quit",
        "quite", "quote", "race", "radio", "rail", "raise", "range", "rank",
        "rapid", "rare", "rate", "rather", "raw", "reach", "react", "real",
        "realm", "reason", "rebel", "recall", "recent", "recipe", "record", "recover",
        "reduce", "refer", "reflect", "reform", "refuse", "regard", "region", "regret",
        "regular", "relate", "relax", "release", "remain", "remark", "remember", "remind",
        "remote", "remove", "rent", "repair", "repeat", "replace", "reply", "report",
        "represent", "require", "rescue", "research", "reserve", "resist", "resolve", "resort",
        "resource", "respect", "respond", "response", "rest", "result", "retire", "return",
        "reveal", "revenue", "review", "reward", "risk", "roast", "rock", "role",
        "roll", "roof", "root", "rope", "rough", "round", "route", "row",
        "royal", "rub", "rude", "rug", "rule", "rural", "rush", "safe",
        "sail", "salad", "sale", "sample", "sand", "satisfy", "sauce", "save",
        "scale", "scan", "scare", "scene", "scheme", "science", "scissors", "scope",
        "score", "scout", "scrap", "screen", "screw", "seal", "search", "season",
        "seat", "secret", "section", "secure", "seed", "seek", "seem", "segment",
        "seize", "select", "self", "senior", "sense", "sentence", "separate", "series",
        "serious", "serve", "session", "settle", "seven", "several", "severe", "sew",
        "sex", "shade", "shadow", "shall", "shame", "shape", "sharp", "she",
        "sheep", "sheet", "shelf", "shell", "shift", "shine", "ship", "shock",
        "shoot", "shore", "shot", "should", "shoulder", "shower", "shut", "shy",
        "sick", "side", "sigh", "sight", "sign", "signal", "silence", "silk",
        "silly", "silver", "similar", "simple", "since", "single", "sink", "sir",
        "site", "six", "size", "skate", "sketch", "ski", "skill", "skin",
        "skirt", "slave", "slice", "slide", "slight", "slim", "slip", "slope",
        "smart", "smell", "smoke", "smooth", "snake", "snap", "snow", "so",
        "soap", "social", "sock", "soft", "soil", "solar", "soldier", "solid",
        "solve", "son", "soon", "sort", "soul", "soup", "source", "south",
        "space", "spare", "special", "speed", "spell", "sphere", "spill", "spin",
        "spirit", "split", "spoke", "sport", "spot", "spray", "spread", "spring",
        "square", "squeeze", "stable", "staff", "stage", "stain", "stair", "state",
        "station", "steady", "steak", "steal", "steam", "steel", "steep", "steer",
        "stem", "step", "stick", "stir", "stock", "stomach", "stone", "store",
        "storm", "stove", "straight", "strange", "strategy", "stream", "street", "stress",
        "stretch", "strict", "strike", "string", "strip", "stroke", "strong", "struggle",
        "studio", "stuff", "stupid", "style", "subject", "submit", "success", "such",
        "sudden", "suffer", "suggest", "suit", "summer", "super", "supply", "support",
        "suppose", "surface", "surprise", "surround", "survey", "survive", "suspect", "sustain",
        "swallow", "swear", "sweat", "sweep", "sweet", "swing", "switch", "symbol",
        "symptom", "system", "tackle", "tail", "tale", "talent", "tall", "tank",
        "tap", "tape", "target", "task", "taste", "tax", "team", "tear",
        "technical", "temperature", "temple", "ten", "tend", "tennis", "tent", "term",
        "test", "text", "than", "their", "them", "theme", "then", "theory",
        "therapy", "there", "these", "they", "thick", "thief", "thin", "third",
        "those", "though", "thought", "thousand", "threat", "three", "throat", "through",
        "thumb", "thursday", "thus", "tide", "tie", "tight", "tin", "tiny",
        "tip", "tire", "title", "to", "tobacco", "toe", "together", "toilet",
        "tomato", "ton", "tone", "tongue", "tonight", "too", "tool", "tooth",
        "top", "topic", "total", "touch", "tough", "tour", "toward", "towel",
        "tower", "town", "toy", "trace", "track", "trade", "tradition", "traffic",
        "trail", "transfer", "transform", "translate", "transport", "tray", "treat", "trend",
        "trial", "tribe", "trick", "trip", "troop", "trouble", "truck", "trust",
        "truth", "tube", "tune", "twin", "two", "type", "typical", "ugly",
        "ultimate", "unable", "uncle", "under", "union", "unit", "united", "universe",
        "university", "unless", "until", "up", "update", "upon", "upper", "upset",
        "urban", "urge", "us", "used", "useful", "usual", "vacation", "vague",
        "valid", "valley", "value", "van", "various", "vast", "vegetable", "vehicle",
        "vendor", "venture", "verb", "verify", "version", "via", "victim", "victory",
        "view", "violate", "violence", "virtual", "virus", "visible", "vision", "visual",
        "vital", "volume", "vote", "voyage", "wage", "wall", "war", "warn",
        "waste", "wave", "we", "weak", "wealth", "weapon", "weather", "web",
        "weigh", "weird", "west", "wet", "wheel", "which", "while", "whip",
        "whisper", "who", "whole", "whom", "whose", "wide", "wife", "wild",
        "wind", "window", "wine", "wing", "winner", "winter", "wipe", "wire",
        "wisdom", "wise", "within", "without", "witness", "wolf", "wonder", "wood",
        "wool", "worry", "worth", "would", "wound", "wrap", "wrist", "yard",
        "yell", "yet", "yield", "young", "your", "youth", "zone", "of",
        "in", "was", "were", "be", "been", "had", "not", "if",
        "having", "zero", "zoo", "zoom", "zebra", "zip", "cyclone", "eight",
        "era", "ignorant", "illegal", "irregular", "odor", "ointment", "ultra", "yacht",
        "xray", "xerox", "xmas", "xylophone"
    )

    /**
     * Levenshtein দূরত্ব; maxDist-এর বেশি হলে null (সারির
     * সর্বনিম্ন মান maxDist ছাড়ালেই তাড়াতাড়ি থেমে যায় —
     * প্রতিটা কি-স্ট্রোকে চলে বলে সস্তা রাখা জরুরি)।
     */
    private fun editDistance(a: String, b: String, maxDist: Int): Int? {
        val n = a.length
        val m = b.length
        if (kotlin.math.abs(n - m) > maxDist) return null
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            var rowMin = curr[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
                if (curr[j] < rowMin) rowMin = curr[j]
            }
            if (rowMin > maxDist) return null
            val tmp = prev
            prev = curr
            curr = tmp
        }
        val d = prev[m]
        return if (d <= maxDist) d else null
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return i
    }

    /** টাইপ করা শব্দের প্রথম অক্ষর ক্যাপিটাল হলে সাজেশনের প্রথম অক্ষরও ক্যাপিটাল (Gboard-ধাঁচে: "Besy" → "Best")। */
    private fun matchCase(suggestion: String, typed: String): String {
        if (typed.isEmpty() || suggestion.isEmpty()) return suggestion
        return if (typed[0].isUpperCase()) suggestion.replaceFirstChar { it.uppercaseChar() } else suggestion
    }

    /** পাশাপাশি দুই অক্ষর উল্টে গেলে (যেমন "wrod" → "word") — একটা ভুল হিসেবে ধরা হয়। */
    private fun isAdjacentTransposition(typed: String, cand: String): Boolean {
        if (typed.length != cand.length) return false
        for (i in 0 until typed.length - 1) {
            val swapped = typed.substring(0, i) + typed[i + 1] + typed[i] + typed.substring(i + 2)
            if (swapped == cand) return true
        }
        return false
    }

    fun suggest(word: String, bangla: Boolean): List<String> {
        if (word.isEmpty()) return emptyList()
        val pool = if (bangla) banglaWords else englishWords
        val lower = word.lowercase()
        // ১. prefix-মিল (এখন case-insensitive — বাক্যের শুরুতে
        // ক্যাপিটাল লিখলেও মিলবে: "Bes" → "best")।
        val prefix = pool.filter { it.lowercase().startsWith(lower) && it.lowercase() != lower }
        // ২. fuzzy — prefix-মিল ৩টার কম হলেই খুঁজবে (নইলে
        // প্রতিটা কি-স্ট্রোকে পুরো তালিকা স্ক্যানের খরচ বাড়ত)।
        // টাইপ করা শব্দ ৩ অক্ষরের কম হলে fuzzy নয় (খুব নয়েজি)।
        // v2.7.18 (১) — প্রথম-অক্ষর-মিলতেই-হবে নিয়ম তুলে
        // দেওয়া হলো: ভুল শব্দের যেকোনো জায়গায় (১ম/২য়/
        // ৩য়...) হতে পারে — "Ypload" → "Upload"।
        // টাইপ করা শব্দটাই ঠিক শব্দ হলে fuzzy নয় (নইলে
        // "hello" লিখলেও "help" দেখাত); prefix-কমপ্লিশন
        // ("good" → "goodbye") তখনও থাকে।
        val exactWord = pool.any { it.lowercase() == lower }
        val fuzzy = if (prefix.size < 3 && lower.length >= 3 && !exactWord) {
            val maxDist = if (lower.length <= 4) 1 else 2
            pool.asSequence()
                .filter { it.lowercase() != lower && !prefix.contains(it) }
                .mapNotNull { cand ->
                    val candLower = cand.lowercase()
                    // (ক) পুরো শব্দের দূরত্ব: "Besy" → "Best" (১);
                    // পাশাপাশি দুই অক্ষর উল্টানোও ১ ধরা হয়
                    // ("wrod" → "word")।
                    // (খ) prefix-দূরত্ব: টাইপ করা শব্দের সমান
                    // লম্বা prefix-এর সাথে ১ ভুল — "scs" →
                    // "school" ("sch"-এর সাথে দূরত্ব ১)।
                    val full = editDistance(lower, candLower, maxDist)
                    val transposed = if (full == null && isAdjacentTransposition(lower, candLower)) 1 else null
                    val fullD = listOfNotNull(full, transposed).minOrNull()
                    val pre = if (candLower.length > lower.length) {
                        editDistance(lower, candLower.take(lower.length), 1)
                    } else {
                        null
                    }
                    val d = listOfNotNull(fullD, pre).minOrNull() ?: return@mapNotNull null
                    // kind ০ = পুরো শব্দের মিল, ১ = শুধু prefix-মিল
                    // (একই দূরত্বে পুরো শব্দের মিল আগে আসে)।
                    val kind = if (fullD != null && fullD <= (pre ?: Int.MAX_VALUE)) 0 else 1
                    Triple(cand, d, kind)
                }
                .sortedWith(
                    compareBy(
                        { it.second },
                        { it.third },
                        { -commonPrefixLength(lower, it.first.lowercase()) }
                    )
                )
                .map { it.first }
                .take(3 - prefix.size)
                .toList()
        } else {
            emptyList()
        }
        return (prefix + fuzzy).take(3).map { matchCase(it, word) }
    }

    /** v2.7.20 (3) — is this token a built-in dictionary word
     *  (English or Bangla)? Ordinary words get no Learned
     *  save-marker. */
    fun isKnownWord(word: String): Boolean {
        val lower = word.lowercase()
        return englishWords.any { it.lowercase() == lower } ||
            banglaWords.any { it.lowercase() == lower }
    }
}

/** v2.7.20 (3) — Learned Dictionary pure helpers (no Android
 *  dependency, verified directly by the kotlinc test
 *  v2720-test.kt). */

/** The whole token before the cursor: up to the last space /
 *  newline / tab (dots and @ included) — currentWord() splits
 *  on '.' so a full email is never one currentWord. */
fun extractFullToken(textBeforeCursor: String): String {
    val idx = textBeforeCursor.indexOfLast { it == ' ' || it == '\n' || it == '\t' }
    return if (idx >= 0) textBeforeCursor.substring(idx + 1) else textBeforeCursor
}

/** Is this token worth offering to save? Email (@ plus a dot
 *  after it), a long digit string (phone number, 7+ digits),
 *  or a token not in the built-in word lists (at least 3
 *  chars, at least one letter). Ordinary dictionary words
 *  return false — no marker. */
fun isSaveWorthyToken(token: String, isKnownWord: (String) -> Boolean): Boolean {
    if (token.isEmpty()) return false
    val at = token.indexOf('@')
    if (at > 0 && token.indexOf('.', at) > at + 1) return true
    val digits = token.count { it.isDigit() }
    if (digits >= 7 && token.all { it.isDigit() || it in "+-()" }) return true
    if (token.length >= 3 && token.any { it.isLetter() } && !isKnownWord(token)) return true
    return false
}

/** If a Learned Dictionary entry matches this prefix (prefix
 *  match, case-insensitive), return the whole entry; null for
 *  an empty prefix or an exact match (already in the field). */
fun learnedSuggestionFor(prefix: String, entries: List<String>): String? {
    if (prefix.isEmpty()) return null
    return entries.firstOrNull {
        it.startsWith(prefix, ignoreCase = true) && !it.equals(prefix, ignoreCase = true)
    }
}
