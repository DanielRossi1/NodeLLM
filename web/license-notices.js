export const notices = [
  ['llama.cpp', [['License', '/licenses/llama.cpp.txt']]],
  ['QuickJS', [['License', '/licenses/quickjs.txt']]],
  ['MicroPython', [['License', '/licenses/micropython.txt']]],
  ['Khronos OpenCL headers', [['License', '/licenses/opencl-headers.txt']]],
  ['NanoHTTPD', [['License', '/licenses/nanohttpd.txt']]],
  ['nlohmann/json', [['License', '/licenses/nlohmann-json.txt']]],
  ['libc++', [['License', '/licenses/libc++.txt']]],
  ['Gson 2.10.1', [['License', '/licenses/gson.txt']]],
  ['Bouncy Castle 1.86 (bcpkix, bcprov, bcutil)', [['License', '/licenses/bouncycastle.txt']]],
  ['PdfBox Android 2.0.27.0', [['License', '/licenses/pdfbox.txt'], ['Notices', '/licenses/pdfbox-NOTICE.txt']]],
  ['Kotlin standard library 2.0.21', [['License', '/licenses/kotlin.txt'],
    ['Copyright', '/licenses/kotlin-copyright.txt'], ['Boost license', '/licenses/kotlin-boost.txt']]],
  ['KaTeX', [['License', '/licenses/katex.txt'], ['Font licenses', '/licenses/katex-fonts.txt']]],
  ['Bricolage Grotesque', [['Font license', '/fonts/bricolage-OFL.txt']]],
];

export function markup() {
  return `<details class="license-notices"><summary>Licenses and notices</summary><ul>${notices.map(([name, links]) =>
    `<li><strong>${name}</strong><div>${links.map(([label, href]) => `<a href="${href}" aria-label="${name}: ${label}" target="_blank" rel="noopener">${label}</a>`).join('')}</div></li>`
  ).join('')}</ul></details>`;
}
