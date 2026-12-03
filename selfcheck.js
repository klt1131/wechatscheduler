/* 静态自检（无编译器可用的替代品）
   1. Kotlin / XML 里引用的 R.* 是否存在于本工程资源
   2. XML 里引用的 @string/@color/@drawable/@layout/@style 是否存在
   3. Manifest 里声明的类是否有对应 .kt 文件
   4. Kotlin 括号配平、package 与目录一致、工程内部 import 是否可解析
   注意：图书馆提供的样式（Widget.Material3.* 等）不算缺失。 */
const fs = require("fs");
const path = require("path");

const ROOT = process.argv[2];
const SRC = path.join(ROOT, "app", "src", "main");

function walk(dir, out = []) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p, out);
    else out.push(p);
  }
  return out;
}

const files = walk(SRC);
const problems = [];

// ---------------- 资源收集 ----------------
const ids = new Set();
const layouts = new Set();
for (const f of files.filter((f) => /res[\\/]layout[\\/].*\.xml$/.test(f))) {
  layouts.add(path.basename(f, ".xml"));
  for (const m of fs.readFileSync(f, "utf8").matchAll(/@\+id\/([A-Za-z_][A-Za-z0-9_]*)/g)) ids.add(m[1]);
}

const strings = new Set();
const colors = new Set();
const localStyles = new Set();
for (const f of files.filter((f) => /res[\\/]values[\\/].*\.xml$/.test(f))) {
  const t = fs.readFileSync(f, "utf8");
  const base = path.basename(f);
  if (base === "strings.xml") for (const m of t.matchAll(/<string name="([^"]+)"/g)) strings.add(m[1]);
  if (base === "colors.xml") for (const m of t.matchAll(/<color name="([^"]+)"/g)) colors.add(m[1]);
  for (const m of t.matchAll(/<style name="([^"]+)"/g)) localStyles.add(m[1]);
}

// 库 / 框架自带的样式前缀，不在本工程 res 中定义
const LIB_STYLE_PREFIXES = [
  "Widget.Material3.",
  "Widget.MaterialComponents.",
  "Widget.AppCompat.",
  "Widget.Material.",
  "Theme.Material3.",
  "Theme.MaterialComponents.",
  "Theme.AppCompat.",
  "ThemeOverlay.Material3.",
  "TextAppearance.Material3.",
  "TextAppearance.AppCompat.",
];
const isLibStyle = (n) => LIB_STYLE_PREFIXES.some((p) => n.startsWith(p));

const drawables = new Set();
for (const f of files) {
  const m = path.relative(SRC, f).replace(/\\/g, "/").match(/^res\/drawable[^/]*\/([^/]+)\.(xml|png|webp|jpg)$/);
  if (m) drawables.add(m[1]);
}

const pools = { id: ids, layout: layouts, string: strings, color: colors, drawable: drawables };

// ---------------- Kotlin 引用检查 ----------------
const ktFiles = files.filter((f) => f.endsWith(".kt"));
for (const f of ktFiles) {
  const t = fs.readFileSync(f, "utf8");
  const rel = path.relative(ROOT, f);
  for (const kind of Object.keys(pools)) {
    for (const m of t.matchAll(new RegExp("R\\." + kind + "\\.([A-Za-z_][A-Za-z0-9_]*)", "g"))) {
      if (!pools[kind].has(m[1])) problems.push(`${rel}: R.${kind}.${m[1]} 不存在`);
    }
  }

  // 括号配平（顺序很重要：先剥字符串，再剥注释。
  // 反过来会把字符串里的 "wechatscheduler://task/" 当成行注释，切断后半行导致假报警）
  const stripped = t
    .replace(/"(?:[^"\\]|\\.)*"/g, '""')
    .replace(/'(?:[^'\\]|\\.)*'/g, "''")
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .replace(/\/\/[^\n]*/g, "");
  const pairs = { "(": ")", "{": "}", "[": "]" };
  const stack = [];
  let broken = null;
  for (const ch of stripped) {
    if (ch === "(" || ch === "{" || ch === "[") stack.push(ch);
    else if (ch === ")" || ch === "}" || ch === "]") {
      const open = stack.pop();
      if (!open || pairs[open] !== ch) { broken = ch; break; }
    }
  }
  if (broken || stack.length) problems.push(`${rel}: 括号不配平（残留 ${stack.join("") || broken}）`);

  // package 与目录一致
  const pkgMatch = t.match(/^\s*package\s+([A-Za-z0-9_.]+)/m);
  if (!pkgMatch) problems.push(`${rel}: 缺少 package 声明`);
  else {
    const dir = path.dirname(f);
    const expected = path.join("java", ...pkgMatch[1].split("."));
    if (!dir.replace(/\\/g, "/").endsWith(expected.replace(/\\/g, "/"))) {
      problems.push(`${rel}: package ${pkgMatch[1]} 与目录不一致`);
    }
  }

  // Char 上调用 String 扩展方法 —— 本机没有 Kotlin 编译器，这类类型错误只能靠正则拦。
  // 真实教训：' '.repeat(n) 编译失败，报 "receiver type mismatch"，
  // public fun CharSequence.repeat(n: Int): String defined in kotlin.text
  const STRING_ONLY = [
    "repeat", "plus", "trim", "trimStart", "trimEnd", "uppercase", "lowercase",
    "contains", "startsWith", "endsWith", "substring", "substringAfter",
    "substringAfterLast", "substringBefore", "substringBeforeLast",
    "replace", "split", "toIntOrNull", "toDoubleOrNull", "padStart", "padEnd",
  ];
  const charCall = new RegExp(
    "'(?:[^'\\\\]|\\\\.)'\\s*\\.\\s*(" + STRING_ONLY.join("|") + ")\\s*\\(",
    "g"
  );
  for (const m of t.matchAll(charCall)) {
    problems.push(
      `${rel}: Char 上调用 .${m[1]}() 会编译失败（应改用双引号字符串）：${m[0]}`
    );
  }
}

// ---------------- 工程内部 import 可解析 ----------------
const GENERATED = new Set(["com.dsh.wechatscheduler.R", "com.dsh.wechatscheduler.BuildConfig"]);

const declared = new Map(); // 全限定类名 -> 文件
for (const f of ktFiles) {
  const t = fs.readFileSync(f, "utf8");
  const pkg = (t.match(/^\s*package\s+([A-Za-z0-9_.]+)/m) || [])[1];
  if (!pkg) continue;
  // 一个 .kt 文件里可以有多个顶层声明（如 AutomationBus.kt 里的 SendJob / A11yBridge），
  // 所以不能只按文件名推断类名。
  const declRe =
    /^(?:(?:internal|private|public|protected)\s+)?(?:(?:data|sealed|abstract|open|enum|annotation)\s+)?(?:class|object|interface)\s+([A-Za-z_][A-Za-z0-9_]*)/gm;
  for (const m of t.matchAll(declRe)) declared.set(pkg + "." + m[1], f);
}

for (const f of ktFiles) {
  const t = fs.readFileSync(f, "utf8");
  for (const m of t.matchAll(/^\s*import\s+(com\.dsh\.wechatscheduler\.[A-Za-z0-9_.]+)/gm)) {
    const fq = m[1];
    if (GENERATED.has(fq)) continue;
    if (!declared.has(fq)) {
      problems.push(`${path.relative(ROOT, f)}: import ${fq} 找不到对应声明`);
    }
  }
}

// ---------------- XML 引用检查 ----------------
for (const f of files.filter((x) => /\.xml$/.test(x) && /res[\\/]/.test(x))) {
  const t = fs.readFileSync(f, "utf8");
  const rel = path.relative(ROOT, f);
  const check = (tag, set, label) => {
    for (const m of t.matchAll(new RegExp("@" + tag + "/([A-Za-z_][A-Za-z0-9_.]*)", "g"))) {
      const n = m[1];
      if (n.startsWith("android:")) continue;
      if (tag === "style" && isLibStyle(n)) continue;
      if (!set.has(n)) problems.push(`${rel}: @${label}/${n} 未定义`);
    }
  };
  check("string", strings, "string");
  check("color", colors, "color");
  check("drawable", drawables, "drawable");
  check("layout", layouts, "layout");
  check("style", localStyles, "style");
}

// ---------------- Manifest 类 ----------------
const manifest = fs.readFileSync(path.join(SRC, "AndroidManifest.xml"), "utf8");
for (const m of manifest.matchAll(/android:name="(?:com\.dsh\.wechatscheduler)?\.([A-Za-z0-9_.]+)"/g)) {
  const cls = m[1];
  if (!declared.has("com.dsh.wechatscheduler." + cls)) {
    problems.push(`Manifest 引用的类不存在: .${cls}`);
  }
}

// ---------------- 汇总 ----------------
console.log(`Kotlin 文件: ${ktFiles.length}`);
console.log(
  `layout: ${layouts.size}  string: ${strings.size}  color: ${colors.size}  drawable: ${drawables.size}  id: ${ids.size}  style: ${localStyles.size}`
);
if (problems.length === 0) {
  console.log("SELF-CHECK OK：资源引用、类名、括号、package 均未发现问题");
} else {
  console.log(`发现 ${problems.length} 个问题：`);
  problems.forEach((p) => console.log("  - " + p));
  process.exitCode = 1;
}