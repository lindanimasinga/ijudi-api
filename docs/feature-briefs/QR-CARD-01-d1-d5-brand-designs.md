# Feature Brief: QR-CARD-01 — D1 Dark and D5 Light Brand Designs

**Feature name:** iZinga QR Card — D1 Dark and D5 Light Brand Designs

**Status:** Approved for Implementation

**Requested by:** Lindani Masinga (co-founder)

**Business objective:** The iZinga QR card — printed and shown on-screen to customers at point of payment — currently renders a plain black-on-white card using generic Arial and a minimal template. The Brand Designer has produced and Lindani has approved two production-ready designs (D1 dark, D5 light) derived from the iZinga brand system: the iZinga wordmark, the three-colour accent stripe (coral / teal / gold), Catamaran ExtraBold typography, and design-system colours (#141414 background and #00A9A1 teal accent for D1; #ffffff background and #D66247 coral accent for D5). Building these designs into the live card generator and the onboarding app's iZinga Card screen eliminates the brand gap between the marketing site and the physical cards drivers and store owners present to customers, and gives field teams a card they can confidently print and use. The backend change targets release 1.22.0 (branched from develop post-1.21.0). The onboarding change ships independently.

**Audience:** Drivers, messengers, store admins (card holders who present the card to customers); iZinga admin (card generator operator)

**Products affected:**
- `ijudi-api` — module `izinga-qrcode-generator` (primary): `QRCodeService.kt`, `CardTheme.kt`, font and logo resources
- `izinga-onboarding` — `UserInfoComponent` (`src/app/user-info/`): on-screen card (`#exportPdf`), Dark/Light toggle, PDF download, font loading

**Out of scope:**
- D2, D3, D4, D6, D7 designs — only D1 and D5 are built in this brief
- The page header above the card in the onboarding app (h2 heading, description paragraph, Copy Link / Share / NFC buttons) — no changes to that area
- The admin card generator page UI (`/admin/cards` in izinga-onboarding) — no changes to the generator page
- The QR content URL — remains `https://tips.izinga.co.za/tip?linkCode=<code>` on the backend and `https://tips.izinga.co.za/tip?messengerId=<userId>` in the onboarding screen
- Any change to `CardTheme` enum value names, the endpoint shape, endpoint parameters, or zip/file naming
- Any change to `cs-lifestyle`, `furniture-delivery-app`, or `ijudi` (Flutter) — shared models and enum values are unchanged
- ~~The D1 trust line — excluded pending Lindani confirmation~~ **RESOLVED 2026-12-10: D1 carries the trust line; see Decision 1 below**
- The Apple Wallet / Google Wallet integration (currently commented out)
- Share text changes in Copy Link / Share buttons

---

## Context: Current State

### A. Backend (`QRCodeService.addTemplateToQRCode`)

The generator produces a 638 × 1011 PNG at 300 DPI (ISO ID-1 portrait, 85.6 × 54 mm). It currently uses:
- Logo: `/izinga-logo.png` scaled to one-quarter of natural dimensions, top-centre
- Heading: Arial plain 52 px in `theme.foreground` colour
- QR: raw `BufferedImage` from ZXing, without a background tile or border
- Label (5-char code): Arial plain 52 px in `theme.foreground`
- `CardTheme.DARK` = `Color.BLACK` background, `Color.WHITE` foreground
- `CardTheme.LIGHT` = `Color(0xFF,0xFF,0xFF)` background, `Color(0x21,0x21,0x21)` foreground

There is no Catamaran font, no accent rule, no code box, no footer stripe, and no white wordmark resource.

### B. Onboarding (`UserInfoComponent`)

The `#exportPdf` section renders:
- `izinga-logo.png` at 160 px width
- Heading: Bootstrap h2, text `'Scan To Pay'` for store admins, `'TIP ME'` for all other roles
- QR: `angularx-qrcode` at 300 px, content `https://tips.izinga.co.za/tip?messengerId=<userId>`, small `izinga-short.png` centre overlay
- Person's name below the QR (shown for non-store-admin roles, blank for store admins)
- "Download As PDF" button via jsPDF `pdf.html()` at 398 × 575 px
- Catamaran is not loaded in this app

---

## Requirements

### Part A — Backend: `izinga-qrcode-generator`

**REQ-A-01:** `CardTheme.DARK` renders the D1 design; `CardTheme.LIGHT` renders the D5 design. Both render at 638 × 1011 px (unchanged output dimensions). All existing callers of `generateQRCodeImage` are unaffected because the method signatures, endpoint, `CardTheme` enum values, and QR content are unchanged.

**REQ-A-02:** Catamaran ExtraBold (weight 800) is bundled as a classpath resource in `izinga-qrcode-generator` under `src/main/resources/fonts/`. It is loaded at service startup via `Font.createFont(Font.TRUETYPE_FONT, ...)` and registered with the local `GraphicsEnvironment`. No dependency on system-installed fonts is assumed (the ECS runtime is Linux with no guaranteed Catamaran installation). A null-check guard logs a clear error at startup if the font resource cannot be loaded. Catamaran is released under the SIL Open Font Licence 1.1; bundling it in the JAR is permitted.

**REQ-A-03:** A white iZinga wordmark PNG (`izinga-logo-white.png`) is added to `src/main/resources/` and used by the D1 rendering path. The existing orange `izinga-logo.png` is used by D5.

**REQ-A-04 (D1 — DARK):** The D1 card is rendered as follows. All pixel values are scaled from the 432 × 685 artboard to the 638 × 1011 output at scale factor ~1.477; the developer derives all measurements from the artboard values in the design fragment at `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/fragments/D1-dark-brand.html` and the rationale at `.../fragments/rationale.md`.
- Background: solid `#141414`
- Logo: white wordmark (`izinga-logo-white.png`), top-centre, artboard size 110 × 37 px
- Heading: "SCAN TO PAY" (or caller-supplied heading), Catamaran ExtraBold, artboard 32 px, colour `#FFFFFF`, centred
- Accent rule: 36 × 3 px artboard, colour `#00A9A1` (teal), centred below heading
- QR tile: white rectangle, artboard padding 12 px, corner radius 8 px artboard; QR module rendered at 272 px artboard within the tile
- Code box: `#2E2E2E` rectangle, corner radius 6 px artboard; 5-char code in monospace weight 700, artboard 32 px, letter-spacing 0.24 em, colour `#FFFFFF`, centred
- Footer domain: `www.izinga.co.za`, artboard 20 px, colour `#888888`, centred
- Bottom stripe: full-width, artboard 8 px height, three equal segments: `#D66247` (coral) | `#00A9A1` (teal) | `#BE833D` (gold), flush to card bottom
- Trust line: "Secure card payment via iZinga Pay", Catamaran Regular, artboard 20 px, colour `#888888`, centred, directly above `www.izinga.co.za` with artboard 6 px gap. **INCLUDED — Lindani confirmed 2026-12-10.** D5 does not carry this line.

**REQ-A-05 (D5 — LIGHT):** The D5 card is rendered as follows. Design fragment: `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/fragments/D5-friendly.html`.
- Background: solid `#FFFFFF`
- Logo: orange wordmark (`izinga-logo.png`), top-centre, artboard size 96 × 44 px
- Heading: "SCAN TO PAY" (or caller-supplied heading), Catamaran ExtraBold, artboard 32 px, colour `#212121`, centred
- Accent rule: 32 × 3 px artboard, colour `#D66247` (coral), centred below heading
- QR tile: white background, 2 px artboard border `#D66247` (coral), corner radius 10 px artboard, artboard padding 12 px; QR module at 268 px artboard
- Code box: background `#FDF3F0`, 1 px artboard border `#EFCFC4`, corner radius 8 px artboard; 5-char code monospace weight 700, artboard 32 px, colour `#212121`, centred
- Footer domain: `www.izinga.co.za`, artboard 17 px, colour `#888888`, centred
- Bottom stripe: same three-colour stripe as D1

**REQ-A-06:** Existing `QRCodeService` test coverage is maintained. New tests cover: (a) D1 output dimensions are 638 × 1011; (b) D5 output dimensions are 638 × 1011; (c) both themes produce a non-empty byte array.

**REQ-A-07:** The developer generates one D1 PNG and one D5 PNG from the running service (local or test harness) and visually verifies them against the reference renders at:
- `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/check/D1-dark-brand.png`
- `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/check/D5-friendly.png`

The visual check confirms: Catamaran heading rendered (not Arial fallback), all design elements present and in correct order, correct colour palette.

**REQ-A-08 (branching):** If PR #170 (`feature/qr-card-default-heading-pay`) has not merged to `develop` at the time work starts, the backend developer branches from `feature/qr-card-default-heading-pay`, not from `develop`. After #170 merges the developer rebases onto `develop` before opening the PR for this change.

---

### Part B — Onboarding: `izinga-onboarding` (`UserInfoComponent`)

**REQ-B-01:** The `#exportPdf` card section is restyled to visually match D1 (dark, background #141414) by default on every page load.

**REQ-B-02:** A Dark/Light toggle control (button group or labelled toggle) is added in the card section. Selecting "Light" switches the card to D5 styling; selecting "Dark" switches back to D1. The choice defaults to Dark on every page load; it is not persisted across sessions.

**REQ-B-03:** The card heading reads "SCAN TO PAY" for all user roles — both drivers/messengers and store admins. The current role-conditional `'TIP ME'` heading is replaced. This is a behaviour change for drivers; see Decisions Needed #2 for Lindani's explicit confirmation before this requirement is built.

**REQ-B-04:** The card includes the footer text `www.izinga.co.za`, centred, colour `#888888`, in the same position as the D1/D5 design spec.

**REQ-B-05:** The card includes the three-colour bottom stripe (coral `#D66247` | teal `#00A9A1` | gold `#BE833D`, equal widths, 8 px equivalent height).

**REQ-B-06:** The name shown in the code-box or pill element (the position below the QR that holds a monospaced identifier on the backend card) is `userProfile.name` for drivers and messengers, and `userProfile.name` for store admins as the default pending Decision Needed #3. The developer applies whatever decision Lindani provides before T8 starts.

**REQ-B-07:** Catamaran ExtraBold (weight 800) is loaded via `@font-face` using locally bundled font assets placed in `src/assets/fonts/`. No runtime dependency on external CDN is acceptable for the card heading font. Catamaran is OFL 1.1; bundling is permitted.

**REQ-B-08:** The PDF download (triggered by "Download As PDF") reproduces the currently selected D1 or D5 theme at ISO ID-1 card proportion with all design elements visible (wordmark, heading, rule, QR, name/code box, `www.izinga.co.za`, stripe). Because jsPDF `pdf.html()` has known limitations with `@font-face` and complex background rendering, the developer may use an HTML5 Canvas capture approach (e.g., `html2canvas` or similar). If a new npm dependency is introduced the developer flags it to the PO before adding it to `package.json`.

**REQ-B-09:** The card renders correctly and without visual regression at 375 px, 768 px, and 1280 px viewport widths in both light and dark app themes (the app's own colour scheme, distinct from the card's D1/D5 setting).

**REQ-B-10:** `ng build` and `ng build --configuration production` both complete with zero TypeScript compilation errors after the change.

**REQ-B-11:** The onboarding branch follows gitflow independently of the backend branch: `feature/qr-card-onboarding-d1-d5` from `develop` → PR → AI Code Review PASS → merge to `develop` → Release Manager.

---

## Acceptance Criteria

### Part A — Backend

**AC-A-01:** Given a D1 card is generated (`theme=DARK`), when the PNG is opened, then: background is #141414; the iZinga white wordmark appears at top-centre; the heading is rendered in Catamaran ExtraBold (not Arial); a teal (#00A9A1) horizontal rule appears below the heading; the QR sits on a white tile; the 5-char code is in a dark (#2E2E2E) pill; `www.izinga.co.za` appears in the footer in grey; and a three-colour stripe is flush to the card bottom.

**AC-A-02:** Given a D5 card is generated (`theme=LIGHT`), when the PNG is opened, then: background is #FFFFFF; the iZinga orange wordmark appears at top-centre; the heading is rendered in Catamaran ExtraBold in dark (#212121); a coral (#D66247) horizontal rule appears below the heading; the QR has a coral border on its tile; the 5-char code is in a coral-tinted (#FDF3F0) box; `www.izinga.co.za` appears in the footer in grey; and the same three-colour stripe is flush to the card bottom.

**AC-A-03:** Given `theme=DARK` or `theme=LIGHT`, when the card is generated, then the PNG dimensions are exactly 638 × 1011 px.

**AC-A-04:** Given a custom heading is passed (e.g. `heading=SCAN+HERE`), when the card is generated for either theme, then the custom heading replaces "SCAN TO PAY" on the card.

**AC-A-05:** Given `./mvnw clean test` is run on the full unscoped suite, then all tests in `izinga-qrcode-generator` pass with no failures.

**AC-A-06:** Given the developer places the generated D1 PNG side-by-side with the reference `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/check/D1-dark-brand.png`, then element order, colour palette, and font rendering match the reference.

**AC-A-07:** Given the developer places the generated D5 PNG side-by-side with the reference `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/check/D5-friendly.png`, then the same layout match requirement holds for D5.

### Part B — Onboarding

**AC-B-01:** Given a driver/messenger opens the iZinga Card screen, when the page loads, then the card renders in D1 (background #141414) with heading "SCAN TO PAY" (subject to Decision Needed #2 confirmation).

**AC-B-02:** Given a store admin opens the iZinga Card screen, when the page loads, then the card renders in D1 with heading "SCAN TO PAY".

**AC-B-03:** Given any user views the card, when they activate the Light toggle, then the card switches to D5 styling (white background, coral accents, orange wordmark, dark heading) without page reload.

**AC-B-04:** Given any user views the card, when they activate the Dark toggle, then the card reverts to D1 styling.

**AC-B-05:** Given a driver/messenger card is rendered, when inspected via `getComputedStyle` and visually, then `userProfile.name` is visible in the code-box / pill position below the QR code.

**AC-B-06:** Given a store admin card is rendered, when inspected, then the name displayed in the pill position matches the decision confirmed in Decision Needed #3 (default applied until then: `userProfile.name`).

**AC-B-07:** Given a user clicks "Download As PDF", when the download completes, then the PDF contains the card in the currently selected theme at the correct card proportion, with all design elements visible and no white box or blank substitution where colours should be.

**AC-B-08:** Given the card is viewed at 375 px viewport width, when inspected visually and with `getComputedStyle`, then all card elements are visible, no overflow occurs, the QR is not clipped, and the stripe is full-width relative to the card.

**AC-B-09:** Given the card is viewed at 768 px and 1280 px viewport widths, then the card is centred and all elements are correctly proportioned.

**AC-B-10:** Given the app's own dark colour scheme is active, when the card screen is opened, then the D1/D5 card renders correctly and the page chrome does not bleed into the card's internal colours.

**AC-B-11:** Given `ng build` and `ng build --configuration production` are run after the change, then both complete with zero TypeScript compilation errors.

---

## Dependencies

- PR #170 (`feature/qr-card-default-heading-pay`, in code review): the backend change shares `QRCodeService.kt`; branch from #170's branch until it merges.
- Catamaran ExtraBold font file(s) (`.ttf`): must be obtained from Google Fonts under OFL 1.1 and committed to both repos. Not currently in either repo.
- White iZinga wordmark asset (`izinga-logo-white.png`): referenced in the D1 design spec; not currently in `izinga-qrcode-generator/src/main/resources/`. Must be provided or derived before T3 starts.
- Release 1.20.0 (backend in progress): backend change targets this release.
- Onboarding release: independent; can proceed and ship in parallel with the backend change.

---

## Risks

**Risk-01 — Catamaran on Linux ECS (backend):** Java's `Font.createFont` requires explicit font registration; if the font resource stream is null at startup the service will silently fall back to a system font and the visual check will fail. REQ-A-02 mandates a startup-time null-check and clear error log. Developer must test in a Docker container that matches the ECS image, not only on macOS.

**Risk-02 — jsPDF CSS limits (onboarding):** `pdf.html()` does not reliably render `@font-face`, CSS `border-radius`, or opaque background colours on elements with custom paint. Canvas-based capture is likely required. Developer confirms approach (and any new library) before writing the PDF code.

**Risk-03 — Bootstrap 4 / BS5 mismatch (onboarding):** Per project memory, the app loads Bootstrap 4.5.0 but many templates use BS5 utilities. The developer must use only BS4-compatible classes in new card markup, or use inline styles for card-interior elements where Bootstrap utilities would silently no-op.

**Risk-04 — `QRCodeService.kt` overlap with PR #170:** The same file is in-flight on branch `feature/qr-card-default-heading-pay`. Branching from that branch avoids a conflict, but if #170 merges before this PR is raised the developer must rebase carefully and confirm `DEFAULT_CARD_HEADING = "SCAN TO PAY"` is not regressed.

**Solution Architect flag:** No shared models, enums, or cross-repo contracts are changed. `CardTheme` enum values are preserved. Solution Architect sign-off is not required for this brief.

---

## Agent Task Breakdown

| Task | Agent | Depends on |
|---|---|---|
| T1: Obtain Catamaran ExtraBold .ttf from Google Fonts; add to `src/main/resources/fonts/`; register via `Font.createFont` at service init; add null-check guard with startup log | iZinga Backend Developer | none |
| T2: Add `izinga-logo-white.png` to `src/main/resources/`; confirm white wordmark with transparent background | iZinga Backend Developer | none |
| T3: Implement D1 rendering in `addTemplateToQRCode` for `CardTheme.DARK` per REQ-A-04 | iZinga Backend Developer | T1, T2 |
| T4: Implement D5 rendering in `addTemplateToQRCode` for `CardTheme.LIGHT` per REQ-A-05 | iZinga Backend Developer | T1 |
| T5: Run `./mvnw clean test` (full unscoped); generate D1 and D5 PNGs; visually verify against reference renders at `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/check/` | iZinga Backend Developer | T3, T4 |
| T6: AI Code Review (backend) — correctness, font-loading safety, Catamaran registration | iZinga Code Reviewer | T5 |
| T7: Bundle Catamaran ExtraBold as `src/assets/fonts/Catamaran-ExtraBold.woff2` in onboarding; add `@font-face` to `styles.css`/`styles.scss` | iZinga Onboarding UI/UX Developer | none |
| T8: Restyle `#exportPdf` block in `UserInfoComponent` to D1/D5; add Dark/Light toggle; implement `www.izinga.co.za` footer and three-colour stripe; apply heading rule (Decision 2) and name/pill rule (Decision 3) | iZinga Onboarding UI/UX Developer | T7, Decisions 2 & 3 confirmed |
| T9: Implement PDF download via canvas capture to reproduce the styled card at card proportion; flag any new npm dependency to PO before adding | iZinga Onboarding UI/UX Developer | T8 |
| T10: Hands-on test at 375/768/1280 px in both app themes; verify PDF download for D1 and D5 | iZinga Onboarding UI/UX Developer | T9 |
| T11: Run `ng build` and `ng build --configuration production`; confirm zero compile errors | iZinga Onboarding UI/UX Developer | T10 |
| T12: AI Code Review (onboarding) — correctness, BS4 compatibility, font loading, PDF rendering, no CDN dependency | iZinga Code Reviewer | T11 |

---

## Marketing Trigger

No. This is an operational card update for field use; the card is a tool given to drivers and store admins to present to customers. No customer-facing campaign launch is triggered by this change.

## UI/UX Designer Required

No separate brief is required. The design specification is complete (D1 and D5 canvases approved by Lindani on 2026-12-10). The iZinga Onboarding UI/UX Developer performs the design-system review of the built onboarding card against the D1/D5 reference renders before the PR is opened. Reference renders: `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/check/D1-dark-brand.png` and `.../check/D5-friendly.png`. Design fragments: `.../fragments/D1-dark-brand.html` and `.../fragments/D5-friendly.html`.

## Legal & Compliance Required

No. The QR card carries no personal data (the QR encodes a 5-char code or existing messengerId; the name on the onboarding screen is the user's own name on their own device). No new data collection, consent flow, or regulatory category is introduced. The card is a print/display artefact. Catamaran is OFL 1.1; iZinga owns the wordmark. The D1 trust line ("Secure card payment via iZinga Pay") was confirmed by Lindani on 2026-12-10 and is included in the D1 build. A Marketing Strategist review of the claim wording is recommended before the card is used in customer-facing campaigns.

---

## Decisions Needed Before Build Starts

These are the only real blockers before T3/T4 (backend) and T8 (onboarding) can begin.

**Decision 1 — D1 trust line.** The D1 design contains the line "Secure card payment via iZinga Pay" (20 px, #888888, below the code box). The designer confirmed it fits in the layout. This brief excludes it from the build because it is an unverified marketing claim not explicitly approved by Lindani. If Lindani confirms inclusion, state: "Include the line 'Secure card payment via iZinga Pay' on the D1 dark card." REQ-A-04 and AC-A-01 will be updated. Default applied until confirmed: exclude the line.

**Decision 2 — Driver heading change on the onboarding card.** The onboarding screen currently shows "TIP ME" for drivers and messengers, and "Scan To Pay" for store admins. REQ-B-03 proposes replacing both with "SCAN TO PAY" to be consistent with Lindani's instruction to remove the word "tip" from card artwork. This is a behaviour change for drivers. Lindani must confirm: "Yes, the onboarding card heading is 'SCAN TO PAY' for all roles including drivers." If not confirmed before T8, the driver path keeps "TIP ME" and only the store admin path changes.

**Decision 3 — Store admin pill/name content.** On the backend card the pill shows the 5-char link code; there is no name. On the onboarding screen the same position currently shows `userProfile.name` for drivers and blank for store admins. The D1/D5 design has a filled pill element. For store admins on the onboarding screen, the pill can show: (a) `userProfile.name`, (b) a store name, or (c) remain blank/hidden. Default applied until confirmed: (a) `userProfile.name` for all roles. If Lindani wants a different value, state it before T8.

---

## Definition of Done

**Part A is done when:** The backend generates a visually correct D1 PNG for `theme=DARK` and a visually correct D5 PNG for `theme=LIGHT`, verified by the developer side-by-side against the reference renders, with Catamaran ExtraBold rendered on both (not Arial), all five design elements present and in the correct order, output dimensions 638 × 1011, full unscoped test suite green, AI Code Review PASS, and the change merged to `develop` and included in release 1.20.0.

**Part B is done when:** The onboarding iZinga Card screen renders D1 by default and D5 on toggle, the heading rule is applied per Decision 2, `www.izinga.co.za` footer and three-colour stripe are present, PDF download reproduces the selected design at card proportion with all elements visible, hands-on test at 375/768/1280 px passed in both app themes, `ng build` and `ng build --configuration production` both green, AI Code Review PASS, and the change merged to `develop` and shipped in its own onboarding release.

---

*Brief authored: 2026-12-10. Design source: canvas approved by Lindani Masinga 2026-12-10. Design fragments and reference renders in `/private/tmp/claude-501/s/768858513936/scratchpad/card-designs/`.*
