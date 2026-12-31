package dev.handypvz

import java.net.URLDecoder

object OzonCodeExtractor {

    const val LOGIN_MARKER = "__LOGIN__"
    const val CHALLENGE_MARKER = "__CHALLENGE__"
    private const val STATUSES_MARKER = "__ORDER_STATUSES__:"
    // Treat a whole run of digits as one candidate, so a longer number cannot be truncated.
    private const val CANDIDATE_PATTERN = """\d(?:[\t \u00a0\u202f]*\d)*[\t \u00a0\u202f]*\*[\t \u00a0\u202f]*\d(?:[\t \u00a0\u202f]*\d)*"""
    private const val CODE_PATTERN = """^\d{8,9}\*\d{4}$"""
    private val candidates = Regex(CANDIDATE_PATTERN)
    private val codePattern = Regex(CODE_PATTERN)
    private val spaces = Regex("""[\t \u00a0\u202f]+""")

    const val JS = """
        (function() {
            function findCode(text) {
                var re = /$CANDIDATE_PATTERN/g;
                var valid = /$CODE_PATTERN/;
                var match;
                while ((match = re.exec(text)) !== null) {
                    var code = match[0].replace(/\s+/g, '');
                    if (valid.test(code)) return code;
                }
                return '';
            }
            var nodes = document.querySelectorAll('span.tsHeadline500Medium');
            for (var i = 0; i < nodes.length; i++) {
                var code = findCode(nodes[i].textContent || '');
                if (code) return code;
            }
            var text = document.body ? document.body.innerText : '';
            var code = findCode(text);
            if (code) return code;

            if (/(робот|captcha|antibot|challenge)/i.test(text)) return '__CHALLENGE__';

            // Only inspect complete, unfiltered order lists. An unknown headline, a partially
            // rendered order or a "load more" control makes the observation ambiguous.
            if (document.readyState === 'complete' && window.location.hostname === 'www.ozon.ru' &&
                /^\/my\/orderlist\/?$/.test(window.location.pathname) && !window.location.search) {
                var controls = document.querySelectorAll('a, button, [role="button"]');
                var more = false;
                for (var k = 0; k < controls.length; k++) {
                    var label = (controls[k].innerText || '').replace(/\s+/g, ' ').trim();
                    if (/^(показать|загрузить|смотреть) ещ[её](\s|$)/i.test(label)) more = true;
                }
                var sections = document.querySelectorAll('section');
                var statuses = [];
                var incomplete = false;
                for (var s = 0; s < sections.length; s++) {
                    var headlines = sections[s].querySelectorAll('span.tsHeadline500Medium');
                    if (!headlines.length && sections[s].querySelector('a[href*="/my/orderdetail"]')) {
                        incomplete = true;
                    }
                    for (var h = 0; h < headlines.length; h++) {
                        var status = (headlines[h].textContent || '').replace(/\s+/g, ' ').trim();
                        if (!status) incomplete = true;
                        else statuses.push(encodeURIComponent(status));
                    }
                }
                if (!more && !incomplete && statuses.length) return '$STATUSES_MARKER' + statuses.join('|');
            }

            var els = document.querySelectorAll('a, button');
            for (var j = 0; j < els.length; j++) {
                var t = (els[j].textContent || '').replace(/\s+/g, ' ').trim();
                if (t.indexOf('Войти') !== -1) return '__LOGIN__';
            }
            return '';
        })();
    """

    sealed class Extract {
        data class Code(val value: String) : Extract()
        object Login : Extract()
        object Challenge : Extract()
        object NoOrder : Extract()
        object None : Extract()
    }

    fun parse(raw: String): Extract {
        val code = candidates.findAll(raw)
            .map { it.value.replace(spaces, "") }
            .firstOrNull { codePattern.matches(it) }
        if (code != null) return Extract.Code(code)
        if (raw.contains(LOGIN_MARKER)) return Extract.Login
        if (raw.contains(CHALLENGE_MARKER)) return Extract.Challenge
        val value = raw.removeSurrounding("\"")
        if (value.startsWith(STATUSES_MARKER)) {
            val statuses = try {
                value.removePrefix(STATUSES_MARKER).split('|').map { URLDecoder.decode(it, "UTF-8") }
            } catch (_: IllegalArgumentException) {
                return Extract.None
            }
            if (statuses.isNotEmpty() && statuses.all(::isNonPickupStatus)) return Extract.NoOrder
        }
        return Extract.None
    }

    private fun isNonPickupStatus(status: String): Boolean = NON_PICKUP_STATUS.containsMatchIn(status.trim())

    private val NON_PICKUP_STATUS = Regex(
        """^(?:Доставим|В пути|Получен(?:о|ы)?|Отмен[её]н(?:о|ы)?)(?:\s|$)""",
        RegexOption.IGNORE_CASE
    )
}

/** Absence must be observed repeatedly; a timeout or any other result breaks the streak. */
internal class OzonNoOrderConfirmation {
    private var observations = 0

    fun observe(extract: OzonCodeExtractor.Extract?) {
        observations = if (extract == OzonCodeExtractor.Extract.NoOrder) observations + 1 else 0
    }

    fun confirmed(): Boolean = observations >= 3
}
