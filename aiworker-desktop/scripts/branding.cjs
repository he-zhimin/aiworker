/**
 * scripts/branding.cjs — Vite plugin for build-time white-label branding.
 *
 * Reads brand settings from branding.config.json (or BRAND_* env overrides)
 * and replaces hardcoded "aiworker" strings in all built files — source code
 * stays untouched.
 *
 * Supported env overrides:
 *   BRAND_NAME, BRAND_TAGLINE, BRAND_TEAM, BRAND_COPYRIGHT,
 *   BRAND_APP_ID, BRAND_GITHUB_URL, BRAND_LOGO_FILE
 */
'use strict'

const fs = require('fs')
const path = require('path')

function loadBrandConfig(rootDir) {
  const configPath = path.join(rootDir, 'branding.config.json')
  let config = {}
  if (fs.existsSync(configPath)) {
    config = JSON.parse(fs.readFileSync(configPath, 'utf-8'))
  }

  // Env vars override the config file.
  const env = process.env
  return {
    name:           env.BRAND_NAME        || config.name        || 'aiworker',
    tagline:        env.BRAND_TAGLINE     || config.tagline     || 'AI Personal Assistant',
    team:           env.BRAND_TEAM        || config.team        || 'aiworker Team',
    copyright:      env.BRAND_COPYRIGHT   || config.copyright   || 'Copyright © 2026 aiworker Team',
    appId:          env.BRAND_APP_ID      || config.appId       || 'com.aiworker.aiworker',
    logoFile:       env.BRAND_LOGO_FILE   || config.logoFile    || 'aiworker_logo_s.png',
  }
}

/**
 * Build the string-replacement table.
 *
 * Order matters: longer/more-specific patterns are replaced first to avoid
 * partial matches (e.g. "aiworker Team" before "aiworker").
 */
function buildReplacements(brand) {
  const replacements = []

  // 1. Copyright line (most specific)
  replacements.push([
    'Copyright © 2026 aiworker Team',
    brand.copyright,
  ])

  // 2. Team name
  replacements.push(['aiworker Team', brand.team])

  // 3. Logo file path
  replacements.push([
    'aiworker_logo_s.png',
    brand.logoFile,
  ])

  // 5. Tagline
  replacements.push([
    'AI Personal Assistant',
    brand.tagline,
  ])

  // 6. Split-span brand name in App.vue template:
  //    <span class="brand-name-primary">AI</span><span class="brand-name-accent">Worker</span>
  //    Replace the inner text so styling classes are preserved but the text
  //    changes. We split the brand name: first half gets "brand-name-primary" class, second
  //    half gets "brand-name-accent" class. If it's a single word, it all goes in "brand-name-primary".
  var half = Math.ceil(brand.name.length / 2)
  var firstPart = brand.name.slice(0, half)
  var secondPart = brand.name.slice(half)
  replacements.push([
    '>AI</span><span class="brand-name-accent">Worker<',
    '>' + firstPart + '</span><span class="brand-name-accent">' + secondPart + '<',
  ])

  // 7. Brand name (catch-all, must come last)
  //    Only replace the exact word "aiworker", not "aiworker" (lowercase,
  //    which is used in H2 database paths and Spring Boot properties that
  //    are coupled with the server and must NOT change).
  replacements.push(['aiworker', brand.name])

  return replacements
}

function applyReplacements(code, replacements) {
  var result = code
  for (var i = 0; i < replacements.length; i++) {
    var from = replacements[i][0]
    var to = replacements[i][1]
    // Use split/join for reliable literal string replacement (no regex
    // escaping issues).
    result = result.split(from).join(to)
  }
  return result
}

/**
 * Vite plugin entry point.
 *
 * Usage in vite.config.ts:
 *   import { brandingPlugin } from './scripts/branding.cjs'
 *   plugins: [brandingPlugin()]
 */
function brandingPlugin(options) {
  options = options || {}
  var rootDir = options.rootDir || process.cwd()
  var brand = loadBrandConfig(rootDir)
  var replacements = buildReplacements(brand)

  var isDefault =
    brand.name === 'aiworker' &&
    brand.tagline === 'AI Personal Assistant' &&
    brand.team === 'aiworker Team'

  if (!isDefault) {
    console.log('[branding] White-label build: "' + brand.name + '" (tagline: "' + brand.tagline + '")')
  }

  return {
    name: 'aiworker-branding',
    enforce: 'pre',

    // Transform JS/TS/Vue source before compilation
    transform: function (code, id) {
      if (id.indexOf('node_modules') !== -1) return null
      // Only process source files that might contain brand strings.
      if (!/\.(ts|js|vue|html|css|cjs|mjs)$/.test(id)) return null
      var result = applyReplacements(code, replacements)
      return result !== code ? { code: result, map: null } : null
    },

    // Transform index.html
    transformIndexHtml: function (html) {
      return applyReplacements(html, replacements)
    },
  }
}

module.exports = { brandingPlugin: brandingPlugin, loadBrandConfig: loadBrandConfig, buildReplacements: buildReplacements }
