## MODIFIED Requirements

### Requirement: Chat read state export carries only the requester's own read state

The archive SHALL contain `chat_read_state.csv` with exactly the columns `conversation_id,last_read_at,receipt_read_at`: one row per `conversation_participants` row of the requester, with the requester's own values. The first two columns are operator decision 2026-12-18 (#682); `receipt_read_at` was added by `chat-read-receipts`. `receipt_read_at` is how far the requester's reading was shown to the other person as read receipts. An unset value (`NULL`) SHALL be empty. The file SHALL be listed in `manifest.json`. The README SHALL explain both columns, the empty value, and that the other person's read state is not included.

The other participant's `last_read_at` and `receipt_read_at` MUST NOT be read by the export or appear in any file. This matches the chat API: neither cursor is ever in a response, and the message list carries only `partner_read_through`, the time of a message the requester sent (`chat-read-receipts`). The requester's `read_receipts_enabled` switch is not exported, like the other privacy switches. A conversation whose partner is shadow-banned or deleted SHALL keep the requester's row, as the in-app conversation list keeps the conversation.

#### Scenario: Own read state is exported, and a conversation never marked read is empty
- **GIVEN** the requester takes part in conversations `X` and `Y` AND marked `X` read through the chat read endpoint's repository AND never marked `Y` read
- **WHEN** the archive is serialized
- **THEN** `chat_read_state.csv` has the header `conversation_id,last_read_at,receipt_read_at`, a row for `X` with the requester's stored `last_read_at` and `receipt_read_at`, and a row for `Y` with both values empty AND `manifest.json` lists the file AND the README explains it

#### Scenario: The other person's read state is absent
- **GIVEN** a conversation where the other participant marked it read and the requester did not
- **WHEN** the requester's and the other participant's archives are serialized
- **THEN** the requester's `chat_read_state.csv` has one row for the conversation, with empty values AND neither of the other participant's timestamps appears in any file of the requester's archive AND they do appear in the other participant's own `chat_read_state.csv`

#### Scenario: A hidden or deleted partner, or leaving, does not drop the requester's row
- **GIVEN** the requester marked three conversations read: one with a shadow-banned partner, one with a deleted partner, and one the requester has left
- **WHEN** the requester's export is gathered
- **THEN** the read state contains all three conversations with the requester's `last_read_at` and `receipt_read_at`


#### Scenario: The shared read cursor is exported as the requester's own, and the switch is not
- **GIVEN** the requester and the other participant both have `receipt_read_at` set, at different times, and the requester's `read_receipts_enabled` is `FALSE`
- **WHEN** the requester's archive is serialized
- **THEN** the requester's row carries the requester's own `receipt_read_at` AND the other participant's `receipt_read_at` appears in no file AND no file carries the switch
