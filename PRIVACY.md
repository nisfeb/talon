# Groundwire Privacy Policy

_Last updated: December 14, 2026_

Groundwire is a chat client for [Urbit](https://urbit.org). It connects your device directly to an Urbit ship that you control. Groundwire has no required backend; three optional services are built in if you choose to enable them: our push notification relay, ~nisfeb (an Armillary vendor that sells AI credit), and Infinitum's SMS invite portal (`portal.infinitum.systems`, operated by Infinitum). Each is described below.

## What we collect

Groundwire itself collects nothing. It has no analytics, no telemetry, no crash reporting and no advertising. Your messages travel between your device and your ship.

There are three exceptions, all optional:

- If you turn on push notifications, the relay keeps what it needs to reach your phone. See "If your notifications go through our relay" below.
- If you buy AI credit from ~nisfeb, that vendor keeps the account it sells to. See "If you buy AI credit from ~nisfeb" below.
- If you connect Infinitum SMS invites on the Invites screen, Infinitum receives what it needs to sign you in and deliver the SMS invite. See "If you send SMS invites through Infinitum" below.

## Where your data lives

- **Your ship.** Messages, channels, and profile data live on the Urbit ship you sign in to. That ship is operated by you (or whoever hosts it for you), not by us.
- **Your device.** Groundwire caches messages, media, and settings locally so the app works offline and starts fast. Your ship URL, session credentials, and (if you connect Infinitum SMS invites) your per-ship Infinitum portal session cookie are stored in the operating system's secure storage (Keychain on iOS). Deleting the app deletes this cache.

## Network connections Groundwire makes

- **Your Urbit ship**: all chat traffic goes directly between your device and your ship.
- **Link previews and remote media**: when a message contains a URL or an image, Groundwire fetches it from that host to display it, like a web browser would.
- **Push notifications (optional)**: for notifications that arrive while Groundwire is closed, your phone is registered with a push relay. See "If your notifications go through our relay" below.
- **Optional AI features (nothing runs until your ship has Armillary credit)**: catch-up summaries, the assistant, dictation and call transcripts run on models bought through Armillary, described below. When you use a feature, the relevant content (the messages you ask about, what you say, a call's audio) is sent to the models your Armillary vendor picks, which keep nothing (zero data retention). Search by meaning runs on your device and sends nothing. Paying for credit turns these features on; each has its own switch to turn it off.
- **Armillary**: you buy model inference through your own Urbit ship, from a vendor ship you choose. If you want to pick your own models or use your own provider key, you do that in Armillary on your ship. Your ship holds the account and the balance. You pay that vendor by card through Stripe or by bitcoin through BTCPay Server, both set up by the vendor. The default vendor is ~nisfeb, which we run; any other vendor is run by whoever owns that ship. In lease mode the vendor mints a capped key at the model provider and Groundwire calls that provider directly. In proxy mode your requests pass through the vendor's ship on the way to the model provider. The vendor sees your ship's name, your balance and your ledger, and in proxy mode it passes your requests on without storing them. If the assistant searches the web or looks up a place and you have no Brave Search key of your own, the search goes through the vendor's ship to Brave Search under the vendor's key; the vendor passes the query on without storing it and counts the search. Orrery on your ship does the same for its own searches when it follows your Armillary account.
- **Friend invites via Infinitum SMS (optional)**: if you leave Infinitum SMS disconnected, Groundwire hands phone and email invites to your device's own SMS or mail app and contacts no invite server. If you connect Infinitum SMS in-app, Groundwire connects to `portal.infinitum.systems` (operated by Infinitum) to sign you in and send SMS invites you explicitly trigger. On iOS, importing contacts reads your device address book locally so you can pick friends to invite; your address book is never bulk-uploaded, and only a specific phone number you choose to invite while connected to Infinitum SMS is sent to `portal.infinitum.systems`. See "If you send SMS invites through Infinitum" below.

## If your notifications go through our relay

A phone can only be woken for a notification by a server, so push notifications that arrive while Groundwire is closed go through a relay. On iPhone this is how every notification arrives; on Android, Groundwire can also keep its own connection instead. Groundwire uses the relay we run unless you point it at one you run yourself, under Settings, Notifications, Background delivery, Endpoint.

How it works depends on your ship:

- **Your ship sends the notifications** (when it runs a version of %trunk with push support). Your ship keeps your phone's registration and decides what notifies you. On iPhone, each notification passes through the relay's gateway to Apple's push service. The relay keeps your phone's push token, under a random handle your ship knows, and the unread count for the app icon badge. No sign-in code or session leaves your ship.
- **The relay watches your ship** (for ships without that support). When you turn notifications on, Groundwire sends the relay your ship's address and your sign-in code (+code), once, over TLS. The relay uses the code to sign in to your ship and keeps only the resulting session cookie, encrypted at rest; it never stores the code. It stays connected to your ship, applies the notification levels you set in Groundwire, and sends a notification when something should reach you. It keeps your ship's name and address, your phone's push token, and its place in your ship's activity.

Either way, a notification carries the sender and a one-line preview of the message, so your phone can show it, and it is handed on to Apple's push service (iPhone) or your UnifiedPush distributor (Android) without being stored. When the relay watches your ship, Unregister under Settings, Notifications, Background delivery deletes your phone's registration and the stored session.

## If you buy AI credit from ~nisfeb

For your ship, ~nisfeb keeps:

- your ship's name, which is the account;
- your balance, plan and subscription, and when your ship last spoke to it;
- a ledger of every credit, refund and charge, with the model, token counts and time of each request. After 90 days a month's rows are folded into totals, and the model and token detail is dropped;
- every checkout you open: amount, payment method, status, and the Stripe or BTCPay Server reference;
- the keys your devices use, by name (such as "Groundwire on iOS 26.0") and by hash, never the key itself once your ship has fetched it;
- how many web and place searches your ship made through ~nisfeb's Brave Search key each month, never the queries.

It does not keep your prompts, the model's answers or your searches: in proxy mode it passes them on without writing them down. It never sees your card number, email or billing address; Stripe or BTCPay Server collect those on their own pages, under their own privacy policies. It shares your ship's name with Stripe and BTCPay Server, to tie a payment to your account, and with OpenRouter, where it names the capped key it makes for you in lease mode. None of it is used for advertising or sold.

The account is kept until it is deleted. To delete it, with its ledger, checkouts and keys, open More on the Armillary card in Groundwire's AI settings and tap Delete account: your ship asks ~nisfeb, which deletes all of it and cancels any subscription. You can also message ~nisfeb from your ship and ask.

## If you send SMS invites through Infinitum

Sending SMS invites through Infinitum is optional and off until you tap Connect Infinitum SMS on the Invites screen. Until you connect it, Groundwire sends nothing to `portal.infinitum.systems` and opens your device's own Messages (`sms:`) or Mail (`mailto:`) app instead.

The portal at `portal.infinitum.systems` is operated by Infinitum, a separate service from the push relay and ~nisfeb. When you connect and use it, Groundwire sends:

- **Your email address and sign-in token** to `portal.infinitum.systems` (`/api/auth/request-link` and `/auth/verify`) to send you a magic sign-in link and exchange it for a portal session cookie.
- **Your portal session cookie and the invitee's E.164 phone number** (whether typed by hand or selected from your iOS device contacts), along with the billing mode and invite expiry window (7 days by default), to `portal.infinitum.systems` (`/api/portal/sms-invites`) each time you send an SMS invite. Groundwire does not send chat messages, DM previews, or your address book.

**Retention and control:**

- On your device, the Infinitum portal session cookie is stored in the operating system's secure storage, scoped to the active ship. Groundwire deletes it when you disconnect Infinitum SMS or sign out of that ship, and Infinitum expires sessions according to its cookie lifetime (up to 7 days unless renewed).
- On Infinitum's servers, SMS invite links expire after 7 days by default; your Infinitum portal account, invite status records, and billing records are kept by Infinitum under its own privacy and retention policies. To stop using the service, disconnect Infinitum SMS on the Invites screen or manage your account at `portal.infinitum.systems`.

## Third parties

Apart from the optional push relay, ~nisfeb (Armillary), and Infinitum (`portal.infinitum.systems`) described above, Groundwire has no backend of its own and does not share data with third parties beyond what those sections list.

Every server Groundwire talks to is either one you specified or an optional built-in service you chose to turn on: your ship, the hosts of links and images in your messages, the push notification relay (if you turned notifications on), your Armillary vendor ship, its model provider and payment page (if you set up Armillary), and `portal.infinitum.systems` (if you connect Infinitum SMS invites). Turn notifications off, turn AI features off, or disconnect Infinitum SMS, and those connections stop.

## Children

Groundwire does not target children. Groundwire itself collects no data; the optional services described above hold only what each section lists.

## Changes

Changes to this policy will be published at this URL with an updated date.

## Contact

Questions: open an issue at [github.com/nisfeb/talon/issues](https://github.com/nisfeb/talon/issues).
