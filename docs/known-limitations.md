# Known limitations

Things that behave in a way a person could notice, written down so that when they are reported we
already know what they are and they do not turn into a mystery.

## The burst rule joins two answers

The context layer assembles a message sent in pieces: «الشيفت» then «8 ساعات» then «هخلص امتى؟» is one
idea, so the parts are joined before classification and no partial part is answered on its own.

The rule that does it (`r00_burst_append`) decides from the shape of the two messages and the gap
between them, and both a bare value and a bare length count as fragments. So after an answer is
finished, if he sends two value messages in a row inside the same window, they are joined: «2 العصر»
followed by «8 ساعات» is read as «2 العصر 8 ساعات» and matched as one message.

This is a person answering a slot twice in a row, which is rare and not on the shift path. It is
recorded rather than fixed because the fix is a judgement about conversation, not a bug: the rule would
need to know that the previous message was already answered, which is a state the engine does not
currently hand it. Do not "fix" it by making fragments stricter without checking the three-message
burst still assembles.

## Context rules that cannot fire yet

`app/src/main/assets/context/rules.json` holds thirty-eight ordered rules. Four of them cannot fire
with the state the engine fills today, because the inputs they test are never set:

- `r06_confirm_yesno` and `r07_confirm_after_slot_ask` need `last_question_kind`, which is always
  `none`, so every confirmation takes `r08_confirm_nothing_asked`.
- `r18_pronoun_many` needs more than one candidate, and `entities` is never filled, so no pronoun ever
  asks which thing he means.
- `r21_return` needs a topic stack, which is never pushed, so «نرجع للشيفت» asks instead of returning.

`r19_pronoun_none` fires only when there is no last intent: with one, a pronoun with no candidates
resolves to it. That is deliberate (a pronoun after an answer almost always means that thing), but it
means a pronoun pointing at something else answers about the last intent.

## shapes.json is documentation

`docs/shapes.json` describes the twelve conversation shapes with worked examples. Nothing loads it. It
used to sit in `assets/context/` next to the files the engine does read, which made it look like
configuration; it is not.
