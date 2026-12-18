# Phase 0 desk checks

> **Research archive.** The source readings and policy observations below are dated. Recheck current terms before distribution. See the [documentation index](README.md) for current guides.

Read on 30 November 2026. This checks, from primary sources where they could be reached, the facts that `docs/proposal.md` rests on and that nobody had verified (appendix A, "Not verified"). It is research, not legal advice. Where a point needs a lawyer, or a question to the organisation, it says so.

How the sources were read, so you can weigh the quotations:

- **Project Gutenberg's pages** were read as raw copies in the Internet Archive's Wayback Machine (never from gutenberg.org itself). The capture date is given with each.
- **OpenAI's pages, Google Play Console help pages, store listings and the apps' own sites** were read through a fetch tool that returns the page text through a small summarising model. The quotations below are as that tool returned them; I could not compare them with the raw page. Treat each as "the page says, as far as the tool showed". Store pages on Google Play were also read raw with `curl` where noted.
- **Search-result snippets and third-party accounts** are labelled as such.
- Nothing here was tried on a phone. No app was installed.

One problem to know first: the book file on this machine (`data/texts/40745/source.txt`) does not contain the licence. It starts at the `*** START OF THE PROJECT GUTENBERG EBOOK 40745 ***` line and ends at the `*** END` line. I downloaded the same file again from the mirror once (`aleph.pglaf.org`, same 8,663 lines) and it has no licence either. So the licence text below comes from the Wayback copy of Project Gutenberg's own licence page, which prints the full licence.

---

## 1. Project Gutenberg's terms

**Answer.** A cleaned copy (header, licence and every mention of Project Gutenberg removed, text unwrapped) may be republished at a public address and inside the app, free or paid, because the licence says Project Gutenberg claims no right to stop that "as long as all references to Project Gutenberg are removed". The price of that route is that the name must not stay on the text; keeping the name brings strict conditions (verbatim copies, the licence attached, royalties if you charge) that a cleaned copy cannot meet. A plain credit in an acknowledgements or about screen is, by Project Gutenberg's own pages, not trademark use, but a store listing is promotional material and is the risky place for the name. The licence's "United States" wording is the open point for anyone publishing from outside the USA.

### 1(a) Republishing a cleaned copy

The governing paragraph is 1.C of the Project Gutenberg License (Wayback capture of `gutenberg.org/policy/license.html`, 16 November 2026, `web.archive.org/web/20261116094507/https://www.gutenberg.org/policy/license.html`):

> "If an individual work is unrestricted by copyright law in the United States and you are located in the United States, we do not claim a right to prevent you from copying, distributing, performing, displaying or creating derivative works based on the work as long as all references to Project Gutenberg are removed."

The explanatory half of the same page says the same in plain words:

> "If you strip the Project Gutenberg license and all references to Project Gutenberg from the text, you are left with a text unrestricted by U.S. intellectual property law. You can do anything you want with that text in the United States and most of the rest of the world."

> "You may still distribute the ebooks if you strip the Project Gutenberg license and all references to Project Gutenberg."

**Route A, name removed.** What it obliges: remove the licence and *all* references to Project Gutenberg from the text you distribute. In practice that means more than the header. The file for book 40745 has the name on three lines: the `START` marker (line 1), a line "End of the Project Gutenberg EBook of ..." (line 8661) and the `END` marker (line 8663). Other books often name Project Gutenberg or Distributed Proofreaders in a transcriber's note inside the body, and the permissions page says "Each eBook that DP contributes has a credit to them at the start". The importer or the preparation step should therefore check for the strings "Gutenberg" and "Distributed Proofreaders" in what it publishes and flag them. Nothing else is asked: no fee, no royalty, no licence file. The permissions page confirms: "'As you please' includes any commercial use, republishing in any format, making derivative works or performances, etc." (Wayback capture of `/policy/permission.html`, 12 November 2026.) It also says Project Gutenberg claims nothing on formatting: "Project Gutenberg claims no copyright for markup, formatting, spelling modernization, etc., and neither can you."

**Route B, name kept.** Paragraph 1.E opens "Unless you have removed all references to Project Gutenberg:" and then requires, among other things:

> 1.E.1: "The following sentence, with active links to, or other immediate access to, the full Project Gutenberg-tm License must appear prominently whenever any copy of a Project Gutenberg-tm work ... is accessed, displayed, performed, viewed, copied or distributed"

> 1.E.4: "Do not unlink or detach or remove the full Project Gutenberg-tm License terms from this work"

> 1.E.7: "Do not charge a fee for access to, viewing, displaying, performing, copying or distributing any Project Gutenberg-tm works unless you comply with paragraph 1.E.8 or 1.E.9."

> 1.E.8: "You pay a royalty fee of 20% of the gross profits you derive from the use of Project Gutenberg-tm works ..."

Paragraph 1.E.6 lets you convert to other formats if you also offer the original form at no cost and keep the full licence in the alternate format. The plain-words half says of this route: "you may only distribute verbatim copies of the ebooks. No changes are allowed to the ebook contents. (Though reformatting the ebook to a different file format is considered okay)." Whether "unwrapped" counts as reformatting is the kind of question this page does not settle. A prepared edition is changed text (cleaned, unwrapped, with structure added), so Route B is the wrong fit and the plan should say Route A.

**What is not settled.**

1. The words "you are located in the United States" in 1.C. The terms of use page (Wayback capture 3 June 2026) says "Project Gutenberg's target audience is United States persons over 13 years of age" and that for "Non-US persons" it "offers no warranty or assurances about copyright status or freedom to access or use its materials outside of the United States". The permissions page says "If you are operating outside of the US, you should get professional guidance on how to proceed for things like redistributing Project Gutenberg's content." So for a publisher outside the USA the text of 1.C does not speak to you directly. Project Gutenberg's position on the text is that nobody holds a US copyright, so there is nothing for it to grant or withhold, but that is a question for a lawyer, and it is also easy to ask Project Gutenberg (the permissions page says to email its leadership with requests that are not covered, and that "Responses are typically received within a day or so").
2. Whether any copyright or database right attaches to the text in the publisher's own country, or in the user's. That is the "rights outside the USA" risk already in the proposal; this check does not change it.
3. The editions. Project Gutenberg says "Project Gutenberg does not promise or enforce adherence to any particular source item", and that it is "the publisher of our eBooks". A translation can have its own protection (see 1(d)).

### 1(b) Crediting: what the trademark terms allow and forbid

What is allowed (permissions page, capture of 12 November 2026):

> "No permission is needed to credit Project Gutenberg as the source of something you use. This applies even for commercial use. A link to the landing page ... of a book is appreciated."

> "It is always OK to cite Project Gutenberg as the publication source ... and it is also OK to not cite Project Gutenberg: your choice."

The licence page lists what counts as trademark use and what does not:

> "Examples of using the Project Gutenberg Trademark: use of 'Project Gutenberg' or 'Gutenberg Project' in the title of a book, in promotional materials, on the cover or descriptions"

> "Examples that do not constitute use of the Project Gutenberg Trademark: references to Project Gutenberg (with links, please!) in acknowledgements sections, reference sections or colophons."

What the trademark rule is for, in Project Gutenberg's words: "This restriction is mainly to prevent you selling things that might be mis-perceived as being sold and/or supported by Project Gutenberg, when Project Gutenberg has no involvement." And for commercial use of the name: "you need to pay royalties for any commercial use (i.e., where you are trading on the Project Gutenberg trademarked name)."

What this means for Libretto:

- **Credit line in the app** (an About or Sources screen, and the colophon of the prepared edition's web page): allowed, free, no permission, even commercially. Link the book's landing page `gutenberg.org/ebooks/<number>`, not a file (the terms of use page says "do not link to specific files or anchors"; a link is only a link, the rule is about linking, not about fetching).
- **App title and icon:** never use the name. That is the clearest trademark use.
- **Store listing:** the licence page names "promotional materials ... or descriptions" as trademark use. A listing saying "free books from Project Gutenberg" is promotional text. The cautious rule is to keep the name out of the store listing and the app's marketing, and to put the credit inside the app and on the web page. This is tighter than section 9 of the proposal, which has the names appear "as plain credits with a non-affiliation line" and does not say where. I could not find a Project Gutenberg page that says whether a factual source mention in a store description counts. That is a question to Project Gutenberg, or a lawyer.
- **Non-affiliation:** no page requires a line, but the stated purpose of the rule (not being "mis-perceived as being sold and/or supported by Project Gutenberg") is exactly what such a line answers.

**Proposed credit wording** (for the About screen and the colophon; not for the store listing):

> Texts: public-domain books from Project Gutenberg (gutenberg.org), cleaned and set for reading along. Libretto is not affiliated with or endorsed by Project Gutenberg. Recordings: LibriVox volunteers (librivox.org), public domain. These works are in the public domain in the USA. In other countries they may still be protected, so check the law where you live.

Per book, on its detail screen: "Text: *Title*, by *Author*, from Project Gutenberg eBook #40745" with the landing-page link. Store listing, if it needs to say where the books come from: "classic books in the public domain" and "volunteer recordings", with the names left to the app itself.

### 1(c) Robots and mirrors for an app on a phone

What the policies say (Wayback captures: robot access page 1 November 2026; terms of use and mirroring how-to 3 June 2026):

> Robot access: "The Project Gutenberg website is intended for human users only. Any perceived use of automated tools to access the Project Gutenberg website will result in a temporary or permanent block of your IP address."

> Terms of use: "If you want to download many books ... or using an automated download software, download them from one of our mirrors, not from the main site." with the footnote "Many books: i.e., more than ~100 per day".

> Terms of use, for apps that use its OPDS feed: "Use a proper user-agent ... Always include a contact address like a web page or email" and "Make no more requests to our servers than a user with a browser typically would make".

> Terms of use, on proxies: "If you are using a commercial product that channels requests through a proxy (such as Amazon Kindle), your address may be blocked due to too much use from that shared proxy address. Instead, see our tablets, phones and eReaders how-to".

> Mirroring how-to, on who may mirror: "Project Gutenberg welcomes sites to mirror (copy) our collection."

What is *not* there: no page says anything about an app on a user's phone downloading single books from a mirror. The nearest rules are the "~100 per day" figure and the OPDS rule above, which concerns the main site's feed. Nothing forbids it; nothing allows it in terms either. The mirror operators are volunteers and may have their own rules (I did not read the list of mirrors).

For Libretto this supports the plan as written (prepared editions carry their text where allowed, never the main site). A phone fetching one book at a time from a mirror is within the spirit of the pages, but many users fetching from one volunteer mirror is a load that mirror's owner did not agree to. The better design is the one already planned: Libretto's own prepared-edition files serve the text (Route A), and a mirror is only used by the preparation tools, with an identifying User-Agent and a pause between requests. Whether an app may point at a mirror directly is a question to the mirror's operator or to Project Gutenberg.

### 1(d) "Public domain in the USA" and users elsewhere

Yes, the terms carry a warning, and the licence requires one on Route B. The sentence in 1.E.1:

> "If you are not located in the United States, you'll have to check the laws of the country where you are located before using this ebook."

Paragraph 1.D: "The Foundation makes no representations concerning the copyright status of any work in any country outside the United States." The permissions page: "Not all items that are public domain in the US are public domain in other countries, and vice versa." The licence page also says Project Gutenberg itself no longer uses the term: "Project Gutenberg no longer uses the term public domain, because of the many different ways people interpret that term". The credit line proposed above repeats the warning in the form of the 1.E.1 sentence. On Route A the sentence is not required, but repeating it is cheap and fits the proposal's own rights rule (filter by author and translator death years).

### Not settled in this section, and who can settle it

| Point | Who |
|---|---|
| Whether "you are located in the United States" in 1.C matters for a publisher outside the USA | A lawyer, or a short email to Project Gutenberg's leadership (permissions page invites it) |
| Whether a factual mention of the name in a store description is "trademark use" | Project Gutenberg (ask), or a lawyer |
| Whether a credit on an About screen counts as a "reference" that breaks Route A | Same. Project Gutenberg's own pages say it does not (acknowledgements are listed as "not trademark use"), but the normative 1.C wording is stricter |
| Whether an app may fetch single books from a mirror | The mirror's operator, or Project Gutenberg |
| Copyright of translations and of the particular edition in the publisher's and users' countries | A lawyer, book by book; the death-year filter is only a rule of thumb |

---

## 2. OpenAI and ChatGPT plan use in a phone app

**Answer.** OpenAI documents the "Sign in with ChatGPT" plan-usage flow for "open-source and locally hosted apps" and sends paid or hosted apps to an interest form for commercial partners. None of the six OpenAI pages I read mentions phones, mobile, or any platform; the redirect it requires is a loopback address (`127.0.0.1`) and the examples are command-line and desktop tools. A free, open-source second app that uses the same published flow fits the documented category on its face, but nothing documents that a phone app, or a second app by the same owner, is covered, and I found no way to register or ask about an open-source app other than the sign-in flow itself and general help channels. The documented consequence of getting it wrong is not stated; the likely practical one is that OpenAI stops the connection for that app.

### What DistillPod's notes and code say

Read at commit `8b204f715d3d175b49089420c0f31e17b79effee` (origin/main, the worktree `/home/andrepaim/src/distillpod-release-039`), read-only.

- `store/play/listing.md`, row 12 of the table of owner decisions: "OpenAI documents ChatGPT plan usage for open-source and locally hosted apps; paid or hosted apps go through an interest form. The documented sign-in redirect is a loopback address on a computer; mobile apps are not mentioned". That is the statement the proposal repeats.
- `docs/android-implementation-plan.md` lines 59 to 63: "OpenAI documents an open-source/local-app flow that lets eligible Plus and Pro users authorize plan-backed requests ... Paid or remotely hosted distribution has additional eligibility considerations." and "It requires an HTTP loopback callback on `127.0.0.1`; this needs a real Android browser/lifecycle experiment."
- `app/src/main/java/dev/distillpod/android/ai/AccountRepository.kt` (lines 55 to 80): the flow is the documented open-source one. The app starts a loopback listener on the phone, opens `https://auth.openai.com/api/accounts/authorize` in the browser with `client_id=dynamic_agent_client` on first use (and `agent_name_hint=DistillPod`), then the saved client id on later sign-ins, an opaque per-installation `ext_agent_host_id`, `response_type=code`, PKCE (`S256`), `scope=openid profile email offline_access resource.invoke chatgpt.tokens.use.direct` and `resource=https://api.openai.com/v1`. `AuthSession.kt` exchanges the code with PKCE and later refreshes with `grant_type=refresh_token`. Requests go to the public Responses endpoint. Tokens are held in an encrypted vault on the phone.
- `docs/android/chatgpt-validation.md`: works on an emulator (1 November) and a Samsung S22 Ultra (2 November), including a token renewal, with one account. "This establishes one account's live authorization and text inference on the emulator. It does not establish all plans/models". So the flow works technically on a phone; that is not the same as being documented as allowed for one.
- Libretto would need no more than a different `agent_name_hint` and its own installation id. The first sign-in registers a client for that app, bound to that user.

### What OpenAI publishes today

All read on 30 November 2026.

- **Overview**, `developers.openai.com/siwc/token-sharing-open-source`: the flow is for "open-source and locally hosted apps". "If you're interested in offering it in a paid or remotely hosted app, complete the interest form." "This does not grant access to their ChatGPT conversations or other account context." Mobile: not mentioned. No separate registration step is described for open-source apps; registration happens in the sign-in flow.
- **Registration and sign-in**, `.../token-sharing-open-source/sign-in`: "Use an HTTP loopback callback on `127.0.0.1` from initial registration onward". "Do not substitute with `localhost`." "Start first-time registration with `client_id=dynamic_agent_client`". "This direct flow needs neither a client secret nor a partner API key." `agent_name_hint` is "display metadata, not identity". "A valid ID token alone does not authorize ChatGPT plan usage." The page states no limit on who may use it and does not mention phones.
- **Preview limitations**, `.../preview-limitations`: "Set `store: false` and `stream: true`." "Audio/video input, the Files upload API, and the transcription API are not supported by this flow." Nothing on eligibility or consequences. (Text-only use, which is what the companion needs, is inside these limits.)
- **Quickstart**, `developers.openai.com/siwc/quickstart`: "Eligible ChatGPT Plus and Pro users can use their ChatGPT plan for AI requests in participating apps." The page describes websites, ChatGPT plugins and open-source clients; local, desktop and mobile apps are "not specifically addressed". "Apps approved for ChatGPT plan usage can also complete eligible AI requests."
- **Request a client ID**, `.../siwc/request-client-id`: Sign in with ChatGPT is "currently offered to a select group of commercial partners". To join the waitlist, use the interest form.
- **The interest form**, `openai.com/form/sign-in-with-chatgpt-interest/`: "If you're a commercial partner interested in integrating Sign in with ChatGPT, complete the form below. If you're an open source developer, explore our developer docs." Work email, company name and website are required.
- **For users**, `learn.chatgpt.com/docs/sign-in-with-chatgpt`: a partner list "Amp Code, Conductor, ... Warp" for plan usage and "Open-source integrations are OpenClaw, OpenCode, Pi, and T3" (desktop and command-line tools). "eligible ChatGPT Go, Plus, Pro, and Business subscribers can also choose to use their ChatGPT plan for AI requests." "App usage counts toward your existing plan limits." "An app's limit is a cap, not a separate allowance"; the user sets a weekly per-app limit between 10% and 100%. Users can disconnect an app in ChatGPT settings. The page does not mention mobile.
- **Help Center article**, `help.openai.com/en/articles/20001542`: "We've launched with a limited set of partners." Plan use is limited to "participating commercial apps and sites that support this feature." "Only sign in to apps and sites you trust." For help it points to OpenAI Support.
- **UI rules**, `.../siwc/ui-ux-guidelines`: label "Continue with ChatGPT"; show "Using ChatGPT plan" with a "Manage usage" link when requests use the plan; "Distinguish ChatGPT plan usage from your app's own subscription or charges".
- **Terms of use** (effective 1 January 2026), `openai.com/policies/terms-of-use/`: you may not "Automatically or programmatically extract data or Output"; "You may not share your account credentials or make your account available to anyone else"; "We reserve the right to suspend or terminate your access to our Services or delete your account if we determine:" (the list of reasons was not in what the tool returned). It does not mention Sign in with ChatGPT.
- **Usage policies** (effective 20 November 2026), `openai.com/policies/usage-policies/`: "breaking or circumventing our rules and safeguards may mean you lose access to our systems or experience other penalties." An approval is needed to "operate a model-access intermediary platform", but the requirement does not apply "solely because an application integrates OpenAI models".
- **Codex sign-in**, `developers.openai.com/codex/auth` (redirects to `learn.chatgpt.com/docs/auth`): about Codex's own CLI and extension. It says nothing about other apps using Codex's sign-in. "API keys are still the recommended default for automation." "Treat `~/.codex/auth.json` like a password". Libretto does not use Codex's credentials; it uses the separate "Sign in with ChatGPT" flow above, as DistillPod does.

### The four questions

1. **What is documented as allowed, for whom, in what kind of app.** Eligible Plus and Pro users (Go and Business also, per the user-facing page), in "open-source and locally hosted apps", with the documented request limits. Paid or remotely hosted apps are routed to a commercial-partner interest form. Platforms are never named.
2. **Is a second, different app using the same flow covered?** The documents never limit the number of apps, and the registration is per app and per user. A second open-source app that follows the same flow fits the same words. But the documents do not say a phone app is "locally hosted", and two pages (Help Center, request-a-client-ID) speak of "participating commercial apps" and "a select group of commercial partners", which pulls the other way. I cannot tell which reading OpenAI would apply. One part of the plan helps: if the report endpoint (section 9) only receives user reports and never sees tokens or prompts, the AI calls still go from the phone to OpenAI, as in DistillPod.
3. **Risk if it is not covered.** To the user: the documents name no penalty for an unregistered or uncovered app. The general terms allow OpenAI to "suspend or terminate" access under conditions I could not see, and the usage policies speak of losing "access to our systems" for circumvention. The most likely effect is narrower: OpenAI declines or revokes the app's registration and the connection stops working. Whether it would ever touch a user's own ChatGPT account is unknown. To the app: the AI companion stops, or the sign-in is refused; nothing documented says more. Both are guesses, not findings. The proposal's point stands that the product leans on this, so it is the one fact in this report whose worst case ends the AI companion.
4. **A way to ask or to register?** For open-source apps, registration is the flow itself (dynamic registration). The interest form is for "commercial partners". I found no page that offers a place to ask whether a particular open-source phone app is covered. The Help Center and OpenAI Support are the nearest channels. Asking is possible, the answer is not guaranteed, and nothing I read says silence means approval.

### Not settled, and who can settle it

| Point | Who |
|---|---|
| Whether OpenAI considers a phone app "locally hosted" and covered | A question to OpenAI Support or the Help Center, from the owner (not me; no personal detail was sent anywhere) |
| What happens to an app or user outside the documented scope | Same; the terms' list of grounds for suspension was not visible in what I read |
| Whether a second app by the same owner needs anything beyond its own dynamic registration | Same |
| Raw wording of the pages (read through a summarising tool) | The owner, by opening the six OpenAI addresses above once |

---

## 3. The name

**Answer.** The proposal's statement that a web search "found no current app in this category" is **wrong**. There is a current Android app called "Libretto" in Books & Reference on Google Play ("a premium, secure reading and study app built for students", by "XDev Company"), and an iPhone and iPad app "Libretto: Read & Study" (an e-book reader with an AI study assistant, updated 28 November 2026). Several other apps share the name in other fields. I could not query any of the four trademark registers, because all four answer only through interactive pages; search-result snippets show US records for LIBRETTO but none I can tie to audiobooks or reading, and they are not authoritative.

### Stores

- **Google Play, 30 November 2026**, `play.google.com/store/search?q=libretto&c=apps` (first 23 results): "Libretto" by Dragonfly Games, LLC (package `com.dfly.libretto`); "Libretto" by XDev Company (`com.libretto.android`); then Italian university-record apps ("Iter - Libretto universitario", "Klim - Libretto Universitario", "LibrettoUni: Voti e Laurea", "App LibrettoMisure").
  - `com.libretto.android` page, read raw: `og:description` "Libretto is a premium, secure reading and study app built for students"; structured data `"applicationCategory":"BOOKS_AND_REFERENCE"`; author "XDev Company". That is the same field as Libretto-the-audiobook-reader.
  - The Dragonfly Games app is a word board game (App Store description: "Libretto combines wordplay and strategy into a deceptively simple board game").
  - The 2014 "Libretto" e-book reader from NYPL Labs (an announcement dated 13 February 2014, Infodocket) did not appear in the Play results. Its present state is not confirmed.
- **App Store (US), 30 November 2026**, `itunes.apple.com/search?term=libretto&entity=software`, 29 results. In or near reading: "Libretto: Read & Study" by Mohammed Elnaggar (Education; "a calm, secure place to read and study your books, in English or Arabic, on iPad and iPhone"; assistant, flashcards; version date 6 November 2026, listed as updated 28 November). Others: "Libretto AI-Chat Client" (a LibreChat front end, INGO HANS KEUTGEN), "Atelier Libretto" (word processor), "Libretto Scala" and "libretto42" (Lemon42), "OperaLibretto" (Book category), "UniLibretto", "ANMAR LIBRETTO" and several opera and student-record apps. Whether the Android and iOS "Libretto" reading apps are one product is not established; both are about "reading and study".
- No app named Libretto offering audiobooks or read-along was found.

### Trademark registers

- **USPTO.** `tmsearch.uspto.gov` loads only as a JavaScript page; I could not run a search. Search-result snippets (third-party sites Justia and Markinton, whose own pages returned HTTP 403 or no DNS answer to me, so I could not open them) list: serial 86544883, registration 5566114, LIBRETTO, Dragonfly Games LLC, Class 9, reported live, last updated March 2026; 74404110, Class 42 software design services, abandoned; 74404111 (Opera Systems, Class 9) dead; 85555160 (Toshiba, Class 9) cancelled 2019. Other snippets show LIBRETTO for wine, shoes and loungewear, and musical instruments. These are search snippets only, not read at the register, and may be out of date.
- **EUIPO.** `euipo.europa.eu/eSearch`: the connection was reset; the page is interactive in any case. A search for EU records found none in Class 9, but the tool said it does not index that database, so this proves nothing.
- **INPI (Brazil).** `busca.inpi.gov.br/pePI/` returned a small page; the search is interactive. A web search found guidance pages only, no record.
- **WIPO Global Brand Database.** `branddb.wipo.int` returned a 1.7 KB shell; the search is interactive.

**So, not queried: USPTO, EUIPO, INPI and WIPO.** For the owner to do by hand, in each: word search "LIBRETTO", exact and "contains", classes 9, 41, 42 (and 38, 16 for e-publications if the register offers them), status live or pending. In the USPTO search, also open serial 86544883 to see its goods. In INPI's BuscaWeb choose "Marca", search "LIBRETTO" by "Radical", classes 9, 41, 42. Also look at who is behind "XDev Company".

### What this means

Two live "Libretto" reading apps (one on Android, in the same Play category) is a real collision risk in practice, whatever the registers show, for store search results, user confusion and any later dispute. This is not legal advice; whether it is a legal problem needs the registers and possibly a lawyer. The cheap option is to choose a name now, before any public file or store listing, while there is only a repository.

---

## 4. Who already does this on Android

**Answer.** The proposal's table is out of date and too optimistic about the gap. As of 30 November 2026, at least two Android apps list the combination on their own pages, and one more is documented on iOS with Android "in development": **Mimesa** (Android, free with in-app purchases, 22,000+ LibriVox recordings and 75,000+ public-domain books, "synced text highlighting"), **HushBook** (Android, free, LibriVox built in, word-by-word highlighting, now also able to follow a real e-book that the user adds) and **Lex** (a LexBooks app with 30,000+ LibriVox audiobooks and "Text-to-audio synchronization", Android listed on its own page but not found on Play). From listings alone I cannot say whether any of them gives a reader of classics the real text, free, with no setup. Mimesa is the one most likely to, and the hour of use should start there.

### What each product is today

| Product | Platform, price | What the source says | Text | Setup |
|---|---|---|---|---|
| **Mimesa** | Android (Play `com.mimesa`), free with in-app purchases, no ads | Play description: "Read and listen together ... follow along with synced text highlighting as narration progresses"; "22,000+ human-narrated LibriVox classic audiobooks"; "75,000+ free public-domain classic audiobooks" [sic]; mimesa.org: "switch between text and audio anytime"; footer credits Standard Ebooks and LibriVox | Not stated whether the read-along text is the real book text or generated | None stated; "ADDED GUEST MODE AND E-MAIL SIGN IN" in the latest notes |
| **HushBook** | Android (Play `com.hushbook.hushbook`), iPhone; free, in-app purchases, "zero anúncios" | Play: "Read the real ebook text, lit word by word as the narrator reads ... Sync works with English ebooks. Your first ebook is free. More ebooks need HushBook Pro"; "Add an audiobook you own and it transcribes the book on your phone"; "FREE CLASSICS FROM LIBRIVOX ... LibriVox and the Internet Archive" | Transcript by default, made on the phone; a real e-book only if the user adds one (first one free) | Pick a book, wait for the on-phone transcript ("Long books take a while on the first pass", hushbook.app), or bring an e-book |
| **Lex** (LexBooks, Inc.) | iOS "Lex Reader" (App Store, free, March 2026); Android: lex-books.com says "has iOS and Android apps", no Play listing found | App Store: "30,000+ human & AI-narrated audiobooks; Text-to-audio synchronization (read along)"; "6,000,000+ books"; free tier includes synchronisation; Premium (Lex AI, offline) about $9.99 a month per a search snippet | lex-books.com: "6M+ books from Gutenberg and the Internet Archive" | Not stated |
| **Chromatics read-along** | iPhone and iPad, free; "Android is in development" (chromatics.mobile/read-along) | "Texts from Project Gutenberg", "Recordings from LibriVox", complete recordings matched to the text page by page; aimed at "adult readers of classic novels" | Real Project Gutenberg text | None stated |
| **"Librivox" / "LibriVox Audiobook"** (Frank Young) | iOS only; $2.99 paid version, free version | App Store: "Read-along: Audio and Text are synchronized. You can read, listen, or read-Along" | Not stated | None stated; no Android version found |
| **LibriVox Audio Books** (BookDesign, `app.librivox.android`) | Android, free with ads and in-app purchases, 4.6 stars from 68,195 ratings; "Pro" (`biz.bookdesign.librivox.pro`) $4.99, no ads | Play description: lists, bookmarks, sleep timer, Android Auto, Google Cast; no mention of text | None | None; listening only, as far as the description shows |
| **Audible "Read & Listen"** | Audible app | HushBook's comparison page (a competitor's account, 30 October 2026): "you'll need both the audiobook and Kindle eBook in your Audible and Kindle libraries" | Real Kindle text, bought | Buy both |
| **Storyteller** | Android app free, 4.6 stars from 83 ratings; needs a self-hosted server | Play: "A self-hosted platform for creating and reading ebooks with synced narration" | Real EPUB aligned to your audio | Server and your own files |
| **SubRead** | Android, F-Droid, AGPL, version 0.9.4, added 27 October 2026 | "Line an audiobook up with its ebook: subtitles and video, made on your device." Needs "both the audiobook and the ebook of the same text" | Real e-book | Own files; ARMv8.2 or newer |
| **ReadAlong** (GitHub) | Android 8+ and desktop, GPLv3, free | "It does not include a book catalogue"; "works with your own audiobook files"; offline transcription, optional EPUB | Transcript or your EPUB | Own files |
| **Lectern** | Play listing exists (`nl.hofstack.lectern`) | Not read; the proposal's row (synthetic voice) stands unchecked | Synthetic voice | Not checked |

### Against the proposal's table

- HushBook: the row says "the text is a transcript". Today it is a transcript by default, but it can also light up a real e-book the user adds, free for the first book. The gap is still "no catalog of real texts", not "transcript only".
- "'Librivox' for iOS": confirmed iOS-only with read-along; no Android version found.
- "LibriVox player apps on Android": confirmed from BookDesign's description (listening only), but a description is not a test. The note that its search found no Android listing is wrong: `app.librivox.android` is the best-known one.
- Not in the table and found: Mimesa, Lex, Chromatics (iOS), SubRead, ReadAlong, a current Libretto-named reading app.
- Audible, Storyteller and Lectern: Audible and Storyteller as stated; Lectern not checked.
- The proposal's own test: "If the hands-on look in Phase 0 finds an Android app that already does all of that well, the proposal should be reconsidered." Mimesa advertises most of it already. That test has not yet been run.

### The three apps for an hour each, and what to look for

1. **Mimesa** (Android; closest on paper). Open *The Crocodile* (Gutenberg 40745) or any classic you know. Does the highlighted text equal the real edition (compare a paragraph with the Gutenberg text), or is it a machine transcript? Does the highlight stay in step for 30 minutes without drifting? Is the whole catalog open without signing up, and what is behind the in-app purchases (AI narration only, or read-along too)? Does the "75,000+" catalog include books that have a LibriVox recording at all, and how many titles have both?
2. **HushBook** (Android). Download a LibriVox classic from Discover and note the wait before read-along starts. Is the default text a transcript, with the errors a reader of classics would notice (names, archaic words)? Then add the real EPUB: how many steps, does the "first ebook free" limit bite, and can it sync a 10-hour book without manual "Align narration"?
3. **Lex** (Android if it exists; otherwise the web app at lex-books.com, noting that the Android claim is unconfirmed). Pick a LibriVox classic with a Gutenberg text. Is the read-along word-level or paragraph-level? Is the real Gutenberg text used? What of this is free, and what needs an account or Premium? If Lex does not run on Android, that itself answers the owner's question for this app.

If you have an iPhone available, Chromatics (free) is the fourth: the same promise as Libretto's, with Gutenberg text, and the only one that says so on its page.

### Owner's question

Does any of them already give a reader of classics the free catalog with the real text and no setup? **Not settled from listings.** On paper, Mimesa (Android) and Lex (iOS, Android unconfirmed) claim the free catalog and the synchronisation; Chromatics claims it on iPhone with real Gutenberg text; HushBook has the catalog and the synchronisation but its default text is a transcript. Only Chromatics states its text source is Project Gutenberg. Whether Mimesa or Lex use real text is unknown. The hour with each is what settles it. If one does it well, section 3 of the proposal says to reconsider.

### Not settled

User reviews were not read (no review text could be fetched); star counts are from Play structured data. No app was run. Prices of in-app purchases and Pro were not found. Lex's Android availability is unconfirmed.

---

## 5. Google Play points

**Answer.** (a) Google's wording is "Apps that generate content using AI must contain in-app user reporting or flagging features that allow users to report or flag offensive content to developers without needing to exit the app." The page does not say whether a form in the app that posts to an endpoint, or an in-app web view, meets it; a native form that stays in the app plainly fits the words, an in-app web view probably does too, an email app does not. (b) Google's page says the 12-tester, 14-day closed test is for "personal developer accounts created after November 13, 2023" and says nothing on whether a second app needs it again; it is not settled and Play Console is where to see it.

### 5(a) Reporting AI-generated content

Google Play Console Help, Developer Program Policy, "AI-Generated Content", `support.google.com/googleplay/android-developer/answer/13985936`, read 30 November 2026 (the page shows no effective date):

> "Apps that generate content using AI must contain in-app user reporting or flagging features"

> "that allow users to report or flag offensive content to developers without needing to exit the app."

The definition: "AI-generated content is content that is created by generative AI models based on user prompts." Examples: "text-based conversational chatbots where chatting is a core feature" and images or videos generated from prompts. The page says developers should use reports "to inform content filtering and moderation".

What the page does not say: any method. It does not name an in-app form, a web view, an email link or a hosted endpoint. So:

- A form inside Libretto that sends to an endpoint: fits the words ("in-app ... without needing to exit the app"); Google gives no example that confirms it.
- An in-app web view (for example Android's Custom Tabs, or a WebView): a web view stays in the app. A Custom Tab opens a browser layer on top and is arguably "exiting". No page says either way.
- An email app (what DistillPod does now): leaves the app, so it does not meet the plain words, as the proposal says.

The proposal's rule (a native report sent from inside the app to a small endpoint, and the maintainer able to show it was received) is consistent with the policy. Whether Google would accept a different form is only learnt by Play review.

### 5(b) The closed test for a second app

Google Play Console Help, "App testing requirements for new personal developer accounts", `support.google.com/googleplay/android-developer/answer/14151465`, read 30 November 2026:

> "must run a closed test for their app with a minimum of 12 testers who have been opted in continuously for at least 14 days."

> It applies to "personal developer accounts created after November 13, 2023"; "Until then, Production and Pre-registration stay disabled."; "At least 12 testers must be opted in to your closed test when you apply for production access."

The page does not say whether the requirement is repeated for each new app, and does not mention a second app. Third-party blogs disagree: one says per account, with each new app needing its own test; another says later apps may be waived; both are unsourced and I could not verify either. The page's reading ("their app", "your closed test", the "Apply for production" form on each app's dashboard) points to per app, but that is an inference.

How to settle it: in Play Console, create the new app and open its Dashboard. If Production is disabled with the "Apply for production" step, it applies to the new app. This costs nothing and can be done before building anything.

### Not settled

Whether in-app web views meet the reporting rule (Google, at review). Whether the closed test repeats per app (Play Console, owner, by hand).

---

## What changes in the plan if these findings stand

1. **Text route (sections 4 and 7, Phase 4 and 5):** prepared editions use Route A: strip all Project Gutenberg references from the published text, check bodies for "Gutenberg" and "Distributed Proofreaders", and add that check to the preparation tools. Add the credit and per-book link on the About and book screens.
2. **Where the names appear (section 9):** keep "Project Gutenberg" out of the store listing, title and icon; credit it inside the app and on the web page. Replace the line about plain credits "never in the title or icon" with this tighter rule, pending an answer from Project Gutenberg.
3. **Rights (section 4):** the "located in the United States" wording in the licence and the "operating outside the US, get professional guidance" line mean a short lawyer or Project Gutenberg question belongs before the first public file in Phase 4 or 5, not at Play release.
4. **Mirrors (section 8):** phones should not fetch books from a mirror directly; Libretto's own prepared files serve the text, and only the preparation tools use a mirror.
5. **Name (section 10, last row):** replace "Web search found no current app in this category" with "a current Android app named Libretto exists in Play's Books & Reference, and an iOS reading app of the same name; registers not yet checked". Do the four register searches by hand, and decide on the name before anything is published.
6. **Competition (section 3):** replace the table with the one above; Mimesa, Lex and Chromatics (iOS) are new. Move the hands-on hour with Mimesa, HushBook and Lex to the start of Phase 0 and make its result the first decision, since one of them may already do what the proposal says is open.
7. **AI companion (section 9, risk table):** the OpenAI point stays open: documented for open-source and locally hosted apps, phones never mentioned, "participating commercial apps" in two places. Ask OpenAI before Phase 3 and plan for the companion being switched off; keep core playback independent of it, as in the proposal.
8. **Play (section 9):** the in-app report rule needs no change. The closed-test question is answered by creating the app in Play Console; do it before Phase 7 planning.
