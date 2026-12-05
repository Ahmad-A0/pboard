package dev.pboard.ime.emoji

import android.content.Context
import android.content.SharedPreferences

/** One page of the emoticon panel: [title] on its tab, [items] in grid order. */
class EmoticonCategory(val title: String, val items: List<String>)

/**
 * The emoticon (":-)") panel's text faces and recently used ones. pboard's own selection of common Western emoticons
 * and kaomoji, grouped by mood; nothing here is taken from another keyboard. Works without any network.
 */
object EmoticonData {
    val categories: List<EmoticonCategory> = listOf(
        EmoticonCategory("Classic", listOf(
            ":)", ":-)", ":D", ":-D", ";)", ";-)", ":P", ":-P",
            ":(", ":-(", ":'(", ":O", ":-O", ":/", ":-/", ":|",
            ":*", ":-*", "XD", "xD", "<3", "</3", "B)", "8-)",
            "O:)", ">:(", ">:)", ":3", "=)", "=D", "^_^", "^^",
            "-_-", "o_O", "O_o", "T_T", ">_<", ":S", ":$", "D:",
        )),
        EmoticonCategory("Happy", listOf(
            "(^_^)", "(^▽^)", "(＾▽＾)", "(*^▽^*)", "(≧▽≦)", "(◕‿◕)", "(｡◕‿◕｡)", "(✿◠‿◠)",
            "(◠‿◠)", "(•‿•)", "ヽ(・∀・)ﾉ", "(ﾉ◕ヮ◕)ﾉ*:･ﾟ✧", "٩(◕‿◕)۶", "(^o^)", "(*^‿^*)", "(⌒‿⌒)",
            "(￣▽￣)", "(^ω^)", "o(^▽^)o", "＼(^o^)／", "(☆▽☆)", "(✧ω✧)", "(o^▽^o)", "ヾ(＾∇＾)",
            "(*≧ω≦*)", "(〃＾▽＾〃)", "(^_−)☆", "(๑˃ᴗ˂)ﻭ",
        )),
        EmoticonCategory("Love", listOf(
            "(♥ω♥)", "(♡˙︶˙♡)", "(っ˘з(˘⌣˘ )", "(｡♥‿♥｡)", "(˘︶˘).｡.:*♡", "(*˘︶˘*).｡.:*♡", "(づ￣ ³￣)づ", "( ˘ ³˘)♥",
            "(´ε｀ )♡", "❤(ˆ⌣ˆԅ)", "(ღ˘⌣˘ღ)", "♡( ◡‿◡ )", "(❤ω❤)", "(灬♥ω♥灬)", "(*♡∀♡)", "♥‿♥",
            "(◕‿◕)♡", "(≧◡≦) ♡", "(´｡• ᵕ •｡`) ♡", "( ´ ▽ ` ).｡ｏ♡", "(◍•ᴗ•◍)❤", "(˶˘ ³˘)♡",
        )),
        EmoticonCategory("Hugs", listOf(
            "(っ´▽｀)っ", "(つ≧▽≦)つ", "(づ｡◕‿‿◕｡)づ", "⊂(・▽・⊂)", "(⊃｡•́‿•̀｡)⊃", "(づ ◕‿◕ )づ", "⊂(◉‿◉)つ", "(っ＾▿＾)",
            "(ღ˘⌣˘)っ", "ʕっ•ᴥ•ʔっ", "⊂(´・ω・｀⊂)", "(つ✧ω✧)つ", "(⊃・ω・)⊃", "(ノ_<。)ヾ(´ ▽ ` )", "(っ◕‿◕)っ", "⊂(￣▽￣)⊃",
        )),
        EmoticonCategory("Strong", listOf(
            "ᕦ(ò_óˇ)ᕤ", "ᕙ(⇀‸↼‶)ᕗ", "ᕦ(•̀_•́)ᕤ", "(ง •̀_•́)ง", "(ง'̀-'́)ง", "ᕙ(`▽´)ᕗ", "( •̀ᴗ•́ )و", "٩(๑•̀ㅂ•́)و",
            "ᕦ( ͡° ͜ʖ ͡°)ᕤ", "(ง ͠° ͟ل͜ ͡°)ง", "ᕙ(^▿^-ᕙ)", "ᕦ(ಠ_ಠ)ᕤ", "(ง^ᗜ^)ง", "ᕦ(✿◠‿◠)ᕤ", "(ง°ل͜°)ง", "ᕙ(•̀‸•́‶)ᕗ",
        )),
        EmoticonCategory("Animals", listOf(
            "ʕ•ᴥ•ʔ", "ʕ·ᴥ·ʔ", "ʕ•̀ω•́ʔ✧", "(ᵔᴥᵔ)", "(=^･ω･^=)", "(=^･^=)", "=^..^=", "(ΦωΦ)",
            "ฅ^•ﻌ•^ฅ", "(^._.^)ﾉ", "~(=^‥^)ノ", "U・ᴥ・U", "▼・ᴥ・▼", "∪･ω･∪", "(・(ｪ)・)", "(•ㅅ•)",
            "(・θ・)", "(・⊝・)", "><((((º>", "<°)))><", "くコ:彡", "~>°)~~~",
        )),
        EmoticonCategory("Surprised", listOf(
            "(°o°)", "(⊙_⊙)", "(O_O)", "(ﾟДﾟ)", "Σ(°△°|||)", "(⊙ω⊙)", "w(°ｏ°)w", "(ʘᗩʘ')",
            "(☉_☉)", "(ﾟoﾟ;)", "∑(O_O;)", "(°ロ°)!", "Σ(っ°Д°;)っ", "(◎_◎;)", "ヽ(°〇°)ﾉ", "(*ﾟﾛﾟ)",
            "(⊙０⊙)", "Σ(ﾟロﾟ)", "(O.O)", "(º﹃º )",
        )),
        EmoticonCategory("Dancing", listOf(
            "♪~ ᕕ(ᐛ)ᕗ", "ヾ(⌐■_■)ノ♪", "┏(＾0＾)┛", "┗(＾0＾)┓", "(~‾▿‾)~", "~(‾▿‾~)", "♪(┌・。・)┌", "ヘ(￣ω￣ヘ)",
            "(ノ^_^)ノ", "ヾ(＾∇＾)ノ♪", "(〜￣▽￣)〜", "〜(￣▽￣〜)", "┌(・。・)┘♪", "└(￣-￣└))", "♪┏(・o･)┛♪", "ᕕ( ᐛ )ᕗ",
            "\\(ﾟｰﾟ\\)", "(/ﾟｰﾟ)/", "~(˘▾˘~)", "(~˘▾˘)~",
        )),
        EmoticonCategory("Shrug", listOf(
            "¯\\_(ツ)_/¯", "┐(￣ヘ￣)┌", "┐(‘～`；)┌", "ヽ(ー_ー )ノ", "¯\\(°_o)/¯", "┐( ˘ ､ ˘ )┌", "╮(︶▽︶)╭", "ʅ(｡◔‸◔｡)ʃ",
            "¯\\_(⊙︿⊙)_/¯", "┐(︶▽︶)┌", "ヽ(´ー`)┌", "┐(´∀｀)┌", "╮(╯_╰)╭", "¯\\_(°ペ)_/¯", "ʅ(°_°)ʃ", "¯\\_( ͡° ͜ʖ ͡°)_/¯",
        )),
        EmoticonCategory("Table flip", listOf(
            "(╯°□°)╯︵ ┻━┻", "(ノಠ益ಠ)ノ彡┻━┻", "┻━┻ ︵ヽ(`Д´)ﾉ︵ ┻━┻", "(┛◉Д◉)┛彡┻━┻", "┬─┬ノ( º _ ºノ)", "(ヘ･_･)ヘ┳━┳",
            "┬──┬◡ﾉ(° -°ﾉ)", "(ﾉ≧∇≦)ﾉ ﾐ ┸━┸", "┻━┻ミ＼(≧ﾛ≦＼)", "(ノ°▽°)ノ︵┻━┻", "(╯'□')╯︵ ┻━┻", "(⌐■_■)ノ︵┻━┻",
        )),
        EmoticonCategory("Disapproval", listOf(
            "ಠ_ಠ", "ಠ‿ಠ", "ಠ~ಠ", "ಠ益ಠ", "ಠ╭╮ಠ", "(ಠ_ಠ)", "ಠ_ಥ", "(¬_¬)",
            "(￢_￢)", "(¬‿¬)", "(-_-)", "(¬､¬)", "(눈_눈)", "(︶︹︺)", "(￣ヘ￣)", "(ー_ー)!!",
            "(ㆆ_ㆆ)", "(⇀_⇀)", "( ͡ಠ ʖ̯ ͡ಠ)",
        )),
        EmoticonCategory("Sad", listOf(
            "(╥﹏╥)", "(T_T)", "(ಥ﹏ಥ)", "(;_;)", "(ToT)", "(´；ω；`)", "( ; ω ; )", "(｡•́︿•̀｡)",
            "(っ˘̩╭╮˘̩)っ", "(ノ_<。)", "(ಥ_ಥ)", "(╯︵╰,)", "(⋟﹏⋞)", "(πーπ)", "(T⌓T)", "(｡╯︵╰｡)",
            "(´;︵;`)", "｡ﾟ･(>﹏<)･ﾟ｡", "(つ﹏<。)", "(*﹏*;)",
        )),
        EmoticonCategory("Nervous", listOf(
            "(^_^;)", "(-_-;)", "(°ー°〃)", "(・_・;)", "(；一_一)", "(⌒_⌒;)", "(＠_＠;)", "(；^ω^)",
            "(・・;)ゞ", "(；・∀・)", "(￣▽￣;)", "(ーー;)", "(^～^;)ゞ", "ヽ(;^o^ヽ)", "(⊙_⊙;)", "(；′⌒`)",
        )),
        EmoticonCategory("Pointing", listOf(
            "(☞ﾟヮﾟ)☞", "☜(ﾟヮﾟ☜)", "☞(•_•)", "(•_•)☜", "(☞^ヮ^)☞", "☜(⌒▽⌒)☞", "( ・ω・)☞", "☜(˚▽˚)☞",
            "(☞ ͡° ͜ʖ ͡°)☞", "(¬_¬)→", "←(¬_¬)", "(☞⌐■_■)☞", "☜(`o´)", "(•̀ᴗ•́)☞", "(σ・ω・)σ", "(σ≧▽≦)σ",
        )),
    )

    /** What TalkBack says for the classic emoticons (spoken as punctuation otherwise). */
    private val NAMES = mapOf(
        ":)" to "Smiling face", ":-)" to "Smiling face", "=)" to "Smiling face", ":3" to "Cat smile",
        ":D" to "Grinning face", ":-D" to "Grinning face", "=D" to "Grinning face",
        ";)" to "Winking face", ";-)" to "Winking face", ":P" to "Face with tongue", ":-P" to "Face with tongue",
        ":(" to "Sad face", ":-(" to "Sad face", ":'(" to "Crying face", "T_T" to "Crying face", "D:" to "Anguished face",
        ":O" to "Surprised face", ":-O" to "Surprised face", "o_O" to "Confused face", "O_o" to "Confused face",
        ":/" to "Unsure face", ":-/" to "Unsure face", ":|" to "Straight face", "-_-" to "Unimpressed face",
        ":*" to "Kiss", ":-*" to "Kiss", "XD" to "Laughing face", "xD" to "Laughing face",
        "<3" to "Heart", "</3" to "Broken heart", "B)" to "Face with sunglasses", "8-)" to "Face with sunglasses",
        "O:)" to "Angel face", ">:(" to "Angry face", ">:)" to "Devilish grin", "^_^" to "Happy face", "^^" to "Happy face",
        ">_<" to "Frustrated face", ":S" to "Worried face", ":$" to "Embarrassed face",
    )

    /** TalkBack label: a name for a classic emoticon, else "<category> kaomoji" (spelled-out symbols help no one). */
    fun spoken(text: String): String {
        NAMES[text]?.let { return it }
        val c = categories.firstOrNull { text in it.items } ?: return "Emoticon"
        return "${c.title} kaomoji"
    }

    // --- recents (app-private, newest first; not recorded in incognito fields) ---
    private const val PREFS = "emoticon"
    private const val KEY_RECENT = "recent"
    const val MAX_RECENT = 32

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun recents(context: Context): List<String> = decode(prefs(context).getString(KEY_RECENT, "").orEmpty())

    fun addRecent(context: Context, emoticon: String) {
        val p = prefs(context)
        p.edit().putString(KEY_RECENT, encode(push(decode(p.getString(KEY_RECENT, "").orEmpty()), emoticon))).apply()
    }

    fun clearRecents(context: Context) = prefs(context).edit().remove(KEY_RECENT).apply()

    /** [item] first, its older copy removed, at most [MAX_RECENT]. */
    fun push(list: List<String>, item: String): List<String> = (listOf(item) + list.filter { it != item }).take(MAX_RECENT)

    // U+0001 never occurs in an emoticon (same encoding as the emoji recents).
    fun encode(list: List<String>) = list.joinToString("\u0001")
    fun decode(s: String) = s.split('\u0001').filter { it.isNotEmpty() }
}
