import { cpSync, mkdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
const root = new URL('../', import.meta.url)
const destination = new URL('public/pdfjs/', root)
mkdirSync(destination, { recursive: true })
for (const directory of ['cmaps', 'standard_fonts', 'wasm']) {
  cpSync(new URL(`node_modules/pdfjs-dist/${directory}`, root), new URL(directory, destination), {
    recursive: true,
  })
}
cpSync(new URL('node_modules/pdfjs-dist/LICENSE', root), new URL('LICENSE', destination))
console.log(`Prepared local PDF.js assets: ${fileURLToPath(destination)}`)
