package uz.droidxscript.ui

// Public bootstrap members only. A trailing question mark denotes an optional argument.
internal val bridgeMembers = mapOf(
    "droidx.device" to listOf(
        "getInfo()", "getBattery()", "getNetwork()", "getLocale()",
    ),
    "droidx.fs" to listOf(
        "readText(path)", "writeText(path, content)", "appendText(path, content)", "readBase64(path)",
        "writeBase64(path, base64)", "exists(path?)", "stat(path?)", "list(path?)", "mkdir(path)",
        "remove(path, recursive?)", "copy(from, to)", "move(from, to)",
    ),
    "droidx.time" to listOf(
        "sleep(ms)", "now()", "setTimeout(fn, ms?, ...args)", "clearTimeout(id)",
        "setInterval(fn, ms?, ...args)", "clearInterval(id)",
    ),
    "droidx.http" to listOf(
        "createAbortController()", "request(options)", "fetch(url, options?)", "get(url, options?)",
        "post(url, body?, options?)", "put(url, body?, options?)", "delete(url, options?)",
    ),
    "droidx.storage" to listOf(
        "get(key, defaultValue?)", "set(key, value)", "remove(key)", "clear()", "keys()",
    ),
    "droidx.ui" to listOf(
        "toast(message, long?)", "alert(title, message?)", "confirm(title, message?)",
        "prompt(title, message?, defaultValue?)",
    ),
    "droidx.clipboard" to listOf(
        "getText()", "setText(text, label?)",
    ),
    "droidx.permissions" to listOf(
        "check(permission)", "checkMultiple(permissions)", "request(permission)",
        "requestMultiple(permissions)",
    ),
    "droidx.crypto" to listOf(
        "sha256(input, encoding?)", "hmacSha256(key, input, encoding?)", "randomUUID()",
        "randomBytes(length)", "base64Encode(input)", "base64Decode(base64)",
    ),
    "droidx.notifications" to listOf(
        "show(titleOrOptions, maybeBody?)", "cancel(id)", "cancelAll()", "areEnabled()",
    ),
    "droidx.lifecycle" to listOf(
        "getState()", "isBackground()", "keepAlive(enabled?)", "onStop(handler)",
    ),
    "droidx.scheduler" to listOf(
        "scheduleOnce(options?)", "schedulePeriodic(options?)", "list(projectId?)",
        "cancel(jobId, projectId?)", "cancelAll(projectId?)",
    ),
    "droidx.env" to listOf(
        "get(key, defaultValue?)", "has(key)", "keys()", "all()",
    ),
    "droidx.server" to listOf(
        "create()", "start(optionsOrHandler, maybeHandler?)", "stop(serverId)", "list()", "stopAll()",
    ),
    "droidx.events" to listOf(
        "emit(topic, payload?)", "on(topic, handler)", "once(topic, handler)", "off(subId)",
        "recent(topic?, limit?)",
    ),
    "droidx.intents" to listOf(
        "getLastIntent(consume?)", "openUrl(url)", "shareText(text, title?)", "launchApp(packageName)",
        "sendBroadcast(action, extras?, packageName?)",
    ),
    "droidx.modules" to listOf(
        "list()", "resolve(specifier)", "clearCache(specifier)",
    ),
    "droidx.android" to listOf(
        "getContext()", "getActivity()", "getSystemService(name, options?)",
        "newInstance(className, args?, options?)", "invokeStatic(className, method, args?, options?)",
        "invoke(handleOrId, method, args?, options?)", "getStaticField(className, field)",
        "getField(handleOrId, field)", "setStaticField(className, field, value, options?)",
        "setField(handleOrId, field, value, options?)", "newArray(componentType, spec)",
        "arrayLength(handleOrId)", "arrayGet(handleOrId, index)", "arraySet(handleOrId, index, value)",
        "arrayToBase64(handleOrId)", "createCallback(interfaceName, handlers)",
        "createBroadcastReceiver(onReceive)", "createNetworkCallback(handlers)",
        "createContentObserver(onChange)", "using(fn)", "release(handleOrId)", "releaseAll()",
        "describe(handleOrId)", "inspect(target)", "getAccessMode()", "class(className)",
        "typed(typeName, value)",
    ),
)
internal val jsMembers = bridgeMembers + mapOf(
    "droidx" to bridgeMembers.keys.map { it.substringAfter('.') } + "require(specifier)",
    "console" to listOf("log(...args)", "info(...args)", "warn(...args)", "error(...args)", "clear()"),
    "JSON" to listOf("parse(text, reviver?)", "stringify(value, replacer?, space?)"),
    "Promise" to listOf("all(iterable)", "allSettled(iterable)", "any(iterable)", "race(iterable)", "resolve(value)", "reject(reason)"),
    "Math" to listOf("abs(x)", "ceil(x)", "floor(x)", "max(...values)", "min(...values)", "random()", "round(x)", "sqrt(x)", "PI"),
    "Object" to listOf("keys(obj)", "values(obj)", "entries(obj)", "assign(target, ...sources)", "freeze(obj)"),
    "Array" to listOf("from(items)", "isArray(value)", "of(...items)"),
    "Date" to listOf("now()", "parse(text)"),
)

internal val jsGlobals = JS_BUILTINS + JS_KEYWORDS + JS_LITERALS
