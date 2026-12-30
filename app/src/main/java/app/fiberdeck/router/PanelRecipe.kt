package app.fiberdeck.router

/**
 * Runtime page-recipe parsing for panel writes (v1.7.0).
 *
 * v1.6.0 device evidence: a MAC-filter entry was listed but the filter
 * stayed off and unblock reverted — the guessed enable/delete writes
 * were not the page's own submits. Like the cookie-tid login fix, the
 * write must be proven from the page itself before anything is sent:
 * this parser extracts, per submit function, the `setAction(...)`
 * target (string concatenation kept as a `{var}` template) and every
 * `addParameter('x.Field', rhs)` pair, plus the form controls
 * (input/select/option state) the page renders. A write is only sent
 * when a recipe identifies action + fields; otherwise the caller
 * reports the missing pieces and sends nothing (confidence gate).
 *
 * Pure Kotlin, unit-tested with fixtures. Diagnostics summaries carry
 * field/control names and enum-like values only — never MAC/IP/token/
 * SSID values.
 */

/** One rendered form control (input or select) from a panel page. */
data class FormControl(
    val id: String?,
    val name: String?,
    val type: String,
    val value: String?,
    val checked: Boolean,
    val options: List<Option> = emptyList(),
) {
    data class Option(val value: String, val label: String, val selected: Boolean)

    val key: String get() = id ?: name ?: ""

    /** Current value as the browser would submit it, when readable. */
    val currentValue: String?
        get() = when {
            options.isNotEmpty() ->
                options.firstOrNull { it.selected }?.value
                    ?: options.firstOrNull()?.value
            type.equals("checkbox", true) || type.equals("radio", true) ->
                if (checked) (value ?: "1") else "0"
            else -> value
        }

    val selectedLabel: String?
        get() = options.firstOrNull { it.selected }?.label
}

/** One `addParameter('x.Field', rhs)` from a submit function. */
data class SubmitParameter(
    /** Full key as written, e.g. `x.MACAddress`. */
    val key: String,
    /** Right-hand side expression, verbatim (trimmed). */
    val rhs: String,
) {
    val prefix: String get() = key.substringBefore('.', "")
    val field: String get() = key.substringAfter('.', key)
    val isToken: Boolean
        // NB: bare `field` inside a getter is the backing-field keyword.
        get() = key.substringAfter('.', key)
            .contains("token", ignoreCase = true)
    /** Control id the rhs reads, e.g. getValue('MacAddr') -> MacAddr. */
    val controlId: String?
        get() = Regex(
            """(?:getValue|getElementById|getCheckVal|getSelectVal)\s*\(\s*['"]([^'"]+)['"]""",
        ).find(rhs)?.groupValues?.get(1)
            ?: Regex("""document\.getElementById\(\s*['"]([^'"]+)['"]""")
                .find(rhs)?.groupValues?.get(1)
    val literalValue: String?
        get() = Regex("""^['"]([^'"]*)['"]$""").find(rhs.trim())
            ?.groupValues?.get(1)
            ?: rhs.trim().takeIf { it.matches(Regex("""-?\d+""")) }
}

/**
 * One submit recipe: a JS function (or plain HTML form) that posts to
 * an add/set/del.cgi action with named parameters.
 */
data class SubmitRecipe(
    val functionName: String,
    /** Action with JS variables kept as `{name}` placeholders. */
    val actionTemplate: String?,
    val parameters: List<SubmitParameter>,
) {
    val kind: CgiKind?
        get() = actionTemplate?.let { action ->
            when {
                action.contains("add.cgi", true) -> CgiKind.ADD
                action.contains("del.cgi", true) ||
                    action.contains("delete.cgi", true) -> CgiKind.DEL
                action.contains("set.cgi", true) -> CgiKind.SET
                else -> null
            }
        }

    private fun queryParam(name: String): String? {
        val query = actionTemplate?.substringAfter('?', "") ?: return null
        return query.split('&').firstNotNullOfOrNull { pair ->
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq).equals(name, true)) {
                pair.substring(eq + 1)
            } else {
                null
            }
        }?.takeIf { it.isNotBlank() }
    }

    val xPathTemplate: String? get() = queryParam("x")
    val yPathTemplate: String? get() = queryParam("y")
    val requestFile: String? get() = queryParam("RequestFile")

    /** Unresolved `{var}` placeholders in the action template. */
    val placeholders: List<String>
        get() = Regex("""[{]([^}]+)[}]""").findAll(actionTemplate.orEmpty())
            .map { it.groupValues[1] }.distinct().toList()

    /**
     * Substitutes known variables (domain, index, …). Null when any
     * placeholder stays unresolved — the gate then refuses the write.
     */
    fun resolveAction(vars: Map<String, String>): String? {
        var action = actionTemplate ?: return null
        for (name in placeholders) {
            val value = vars[name]
                ?: vars.entries.firstOrNull {
                    it.key.equals(name, ignoreCase = true)
                }?.value
                ?: return null
            action = action.replace("{$name}", value)
        }
        return action
    }

    fun hasField(vararg parts: String): Boolean =
        parameters.any { param ->
            parts.any { param.field.contains(it, ignoreCase = true) }
        }

    /** Why this recipe cannot be trusted for a write, or null if proven. */
    fun missingPieces(requireParameters: Boolean = true): List<String> {
        val missing = mutableListOf<String>()
        if (actionTemplate == null) missing += "submit action"
        if (kind == null) missing += "add/set/del.cgi target"
        val x = xPathTemplate
        if (x == null) {
            missing += "x= tree path"
        } else if (x.startsWith("{") && x.endsWith("}") && kind != CgiKind.DEL) {
            // Add/set need a known collection/object; a bare variable is
            // only resolvable for delete (the entry's own domain).
            missing += "concrete x= tree path"
        }
        if (requireParameters && parameters.none { !it.isToken }) {
            missing += "write fields"
        }
        return missing
    }

    val proven: Boolean get() = missingPieces().isEmpty()
}

object PanelRecipe {

    // ---- form controls -----------------------------------------------------

    fun parseControls(html: String): List<FormControl> {
        val controls = mutableListOf<FormControl>()
        Regex("""(?is)<input\b[^>]*>""").findAll(html).forEach { match ->
            val tag = match.value
            controls += FormControl(
                id = attr(tag, "id"),
                name = attr(tag, "name"),
                type = attr(tag, "type") ?: "text",
                value = attr(tag, "value"),
                checked = Regex("""(?i)\bchecked\b""").containsMatchIn(tag),
            )
        }
        Regex("""(?is)<select\b([^>]*)>(.*?)</select>""").findAll(html)
            .forEach { match ->
                val tag = match.groupValues[1]
                val options = Regex(
                    """(?is)<option\b([^>]*)>([^<]*)</option>""",
                ).findAll(match.groupValues[2]).map { option ->
                    FormControl.Option(
                        value = attr(option.groupValues[1], "value")
                            ?: Parsers.stripTags(option.groupValues[2]),
                        label = Parsers.stripTags(option.groupValues[2]),
                        selected = Regex("""(?i)\bselected\b""")
                            .containsMatchIn(option.groupValues[1]),
                    )
                }.toList()
                controls += FormControl(
                    id = attr(tag, "id"),
                    name = attr(tag, "name"),
                    type = "select",
                    value = null,
                    checked = false,
                    options = options,
                )
            }
        return controls
    }

    private fun attr(tag: String, name: String): String? =
        Regex("""(?i)\b$name\s*=\s*["']([^"']*)["']""").find(tag)
            ?.groupValues?.get(1)
            ?: Regex("""(?i)\b$name\s*=\s*([^\s>]+)""").find(tag)
                ?.groupValues?.get(1)

    /** Control whose id/name contains any of [parts] (priority order). */
    fun controlFor(
        controls: List<FormControl>,
        vararg parts: String,
    ): FormControl? {
        for (part in parts) {
            controls.firstOrNull {
                it.key.contains(part, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    // ---- submit functions ----------------------------------------------------

    /** Brace-matched `function name(...) { ... }` bodies. */
    internal fun jsFunctions(html: String): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        val header = Regex("""function\s+([A-Za-z_$][\w$]*)\s*\([^)]*\)\s*[{]""")
        for (match in header.findAll(html)) {
            val start = match.range.last // the '{'
            var depth = 0
            var i = start
            var quote: Char? = null
            while (i < html.length) {
                val c = html[i]
                when {
                    quote != null -> {
                        if (c == '\\') i++
                        else if (c == quote) quote = null
                    }
                    c == '\'' || c == '"' -> quote = c
                    c == '{' -> depth++
                    c == '}' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                i++
            }
            if (i < html.length) {
                result += match.groupValues[1] to html.substring(start + 1, i)
            }
        }
        return result
    }

    /** Balanced `(...)` argument text starting at the '(' index. */
    private fun balancedArgs(text: String, openParen: Int): String? {
        var depth = 0
        var quote: Char? = null
        var i = openParen
        while (i < text.length) {
            val c = text[i]
            when {
                quote != null -> {
                    if (c == '\\') i++
                    else if (c == quote) quote = null
                }
                c == '\'' || c == '"' -> quote = c
                c == '(' -> depth++
                c == ')' -> {
                    depth--
                    if (depth == 0) return text.substring(openParen + 1, i)
                }
            }
            i++
        }
        return null
    }

    /** Splits on top-level commas (quotes/parens aware). */
    internal fun splitTopLevel(expr: String, separator: Char): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var quote: Char? = null
        var current = StringBuilder()
        var i = 0
        while (i < expr.length) {
            val c = expr[i]
            when {
                quote != null -> {
                    current.append(c)
                    if (c == '\\' && i + 1 < expr.length) {
                        current.append(expr[++i])
                    } else if (c == quote) {
                        quote = null
                    }
                }
                c == '\'' || c == '"' -> {
                    quote = c; current.append(c)
                }
                c == '(' || c == '[' -> {
                    depth++; current.append(c)
                }
                c == ')' || c == ']' -> {
                    depth--; current.append(c)
                }
                c == separator && depth == 0 -> {
                    parts += current.toString(); current = StringBuilder()
                }
                else -> current.append(c)
            }
            i++
        }
        parts += current.toString()
        return parts.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /**
     * JS string-concatenation expression -> template: literals verbatim,
     * identifiers/member reads as `{name}`, getValue('id') as
     * `{control:id}`.
     */
    internal fun exprToTemplate(expr: String): String {
        val out = StringBuilder()
        for (part in splitTopLevel(expr, '+')) {
            val literal = Regex("""^['"](.*)['"]$""", RegexOption.DOT_MATCHES_ALL)
                .find(part)?.groupValues?.get(1)
            when {
                literal != null -> out.append(literal)
                part.contains("getValue") || part.contains("getElementById") -> {
                    val id = Regex("""['"]([^'"]+)['"]""").find(part)
                        ?.groupValues?.get(1) ?: "?"
                    out.append("{control:$id}")
                }
                else -> {
                    val name = part.substringAfterLast('.')
                        .trim().trimEnd(')', '(', ';')
                    out.append("{").append(name).append("}")
                }
            }
        }
        return out.toString()
    }

    fun parseSubmitRecipes(html: String): List<SubmitRecipe> {
        val recipes = mutableListOf<SubmitRecipe>()
        for ((name, body) in jsFunctions(html)) {
            val action = extractAction(body)
            val parameters = extractParameters(body)
            if (action == null && parameters.isEmpty()) continue
            // Only keep functions that look like submits.
            if (action == null &&
                !body.contains("submit", ignoreCase = true)
            ) {
                continue
            }
            recipes += SubmitRecipe(name, action, parameters)
        }
        // Plain HTML forms: action + named inputs as parameters.
        Regex("""(?is)<form\b([^>]*)>(.*?)</form>""").findAll(html)
            .forEach { form ->
                val action = attr(form.groupValues[1], "action")
                    ?.takeIf { it.contains(".cgi", true) } ?: return@forEach
                val params = parseControls(form.groupValues[2])
                    .mapNotNull { control ->
                        val key = control.name ?: control.id ?: return@mapNotNull null
                        if (!key.contains('.')) return@mapNotNull null
                        SubmitParameter(key, "'${control.currentValue ?: ""}'")
                    }
                recipes += SubmitRecipe("htmlForm", action, params)
            }
        return recipes.distinctBy { it.functionName to it.actionTemplate }
    }

    private fun extractAction(body: String): String? {
        // Form.setAction('add.cgi?x=...' + var + '&RequestFile=...')
        Regex("""setAction\s*\(""").find(body)?.let { match ->
            val open = body.indexOf('(', match.range.first)
            balancedArgs(body, open)?.let { return exprToTemplate(it) }
        }
        // form.action = '...' + var; / location = 'del.cgi?...'
        Regex("""(?:\.action|location(?:\.href)?)\s*=\s*([^;]+);""")
            .find(body)?.let { match ->
                val template = exprToTemplate(match.groupValues[1])
                if (template.contains(".cgi", true)) return template
            }
        // Bare cgi string built in the function.
        Regex("""['"]([^'"]*(?:add|set|del|delete)\.cgi[^'"]*)['"]""")
            .find(body)?.let { return it.groupValues[1] }
        return null
    }

    private fun extractParameters(body: String): List<SubmitParameter> {
        val params = mutableListOf<SubmitParameter>()
        Regex("""addParameter\s*\(""").findAll(body).forEach { match ->
            val open = body.indexOf('(', match.range.first)
            val args = balancedArgs(body, open) ?: return@forEach
            val parts = splitTopLevel(args, ',')
            if (parts.size < 2) return@forEach
            val key = Regex("""^['"]([^'"]+)['"]$""").find(parts[0])
                ?.groupValues?.get(1) ?: return@forEach
            params += SubmitParameter(key, parts.drop(1).joinToString(","))
        }
        return params
    }

    /**
     * Best recipe of [kind] whose parameters/action mention any of
     * [parts] (priority order); falls back to the only recipe of that
     * kind when unambiguous.
     */
    fun recipeFor(
        recipes: List<SubmitRecipe>,
        kind: CgiKind,
        vararg parts: String,
    ): SubmitRecipe? {
        val ofKind = recipes.filter { it.kind == kind }
        for (part in parts) {
            ofKind.firstOrNull { recipe ->
                recipe.hasField(part) ||
                    recipe.xPathTemplate?.contains(part, true) == true ||
                    recipe.functionName.contains(part, true)
            }?.let { return it }
        }
        return ofKind.singleOrNull()
    }

    // ---- diagnostics (redacted) ---------------------------------------------

    /**
     * Recipe summary for diagnostics: function names, cgi targets with
     * tree paths, field names, control names/types and enum-like
     * current values (enable/mode/policy/right only). No MAC/IP/token/
     * SSID values ever.
     */
    fun summaryLines(label: String, page: PanelPage): List<String> {
        val recipes = parseSubmitRecipes(page.html)
        val controls = parseControls(page.html)
        val lines = mutableListOf<String>()
        lines += "recipe $label page=${page.path} tokenField=" +
            if (page.token != null) "present" else "absent"
        if (recipes.isEmpty()) {
            lines += "recipe $label: no submit recipe found in page JS"
        }
        for (recipe in recipes.take(8)) {
            val fields = recipe.parameters.joinToString(",") { it.key }
                .ifEmpty { "none" }
            val missing = recipe.missingPieces(
                requireParameters = recipe.kind != CgiKind.DEL,
            )
            lines += "recipe $label fn=${recipe.functionName} " +
                "kind=${recipe.kind ?: "?"} x=${recipe.xPathTemplate ?: "?"} " +
                "fields=[$fields]" +
                if (missing.isEmpty()) " proven" else " missing=${missing.joinToString("/")}"
        }
        val interesting = controls.filter { control ->
            val key = control.key.lowercase()
            listOf("enable", "mode", "policy", "right", "ssid", "filter")
                .any { key.contains(it) }
        }
        for (control in interesting.take(10)) {
            val enumValue = control.selectedLabel
                ?: control.currentValue?.takeIf {
                    it.matches(Regex("""[A-Za-z0-9_-]{1,16}"""))
                }
            lines += "recipe $label control ${control.key} " +
                "type=${control.type} value=${enumValue ?: "?"}"
        }
        return lines
    }
}
