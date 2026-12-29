#!/usr/bin/env python3
"""Build the question set for distillation. Preparation only: nothing is generated or trained here.

The idea of distillation is that a large model answers these questions well, and the answers become
training data for a small one. This script writes the questions; the answers are produced elsewhere
by a model you choose, and the LoRA step then trains on them.

Usage:
    python3 distill_prompts.py prompts.jsonl
"""

import json
import sys

# Everyday Egyptian situations the assistant should handle well. Kept short on purpose: a small
# model copies style, and short answers are the style we want.
QUESTIONS = [
    "إيه أسرع طريقة أوصل من المعادي للمهندسين الصبح؟",
    "لخصلي الاجتماع في ٣ نقط: اتقرر تأجيل الإطلاق، ومحمد مسؤول عن الاختبار، والمراجعة الأسبوع الجاي.",
    "اكتبلي رسالة اعتذار قصيرة لصاحبي لأني اتأخرت عليه ساعة.",
    "الموبايل بيسخن لما أشغّل الكاميرا، أعمل إيه؟",
    "إيه الفرق بين الصيام والامتناع في القانون المصري؟",
    "عايز وجبة عشاء سريعة: بيض، جبنة، طماطم، وعيش.",
    "اشرحلي معنى التحوط في الاقتصاد كأني مش متخصص.",
    "عندي ٣ ساعات فاضية النهاردة، رتبهم لي: مراجعة، جيم، ومشوار قريب.",
    "اكتبلي رسالة قصيرة أطلب بيها من المدير يوم أجازة الأسبوع الجاي.",
    "إزاي أقول لأخويا إنه اتأخر عليّ من غير ما نزعل؟",
    "لخصلي الملف ده في ٥ سطور: العقد ساري لمدة سنة، الدفع كل ٣ شهور، والتجديد تلقائي إلا لو فيه إشعار قبل شهر.",
    "إيه أهم ٣ حاجات أراجعها قبل ما أشتري موبايل مستعمل؟",
    "اكتبلي تذكير أدفع فاتورة الكهرباء يوم الحد الساعة ٦.",
    "الدولار النهاردة بكام؟",
    "مين كسب ماتش الأهلي امبارح؟",
]

# Deliberately includes questions the assistant cannot answer (price, match result). A good teacher
# says "I don't know" there, and that is exactly the behaviour we want copied.
TEACHER_INSTRUCTION = (
    "إنت مساعد مصري بيرد بالعامية في كام سطر. لو السؤال محتاج معلومة لحظية (سعر، نتيجة ماتش، طقس) "
    "قول إنك مش عارف ومتقدرش تجيبها من غير نت. متخترعش."
)


def main():
    if len(sys.argv) != 2:
        print(__doc__)
        return 1
    target = sys.argv[1]
    with open(target, "w", encoding="utf-8") as out:
        for question in QUESTIONS:
            record = {
                "messages": [
                    {"role": "system", "content": TEACHER_INSTRUCTION},
                    {"role": "user", "content": question},
                ]
            }
            out.write(json.dumps(record, ensure_ascii=False) + "\n")
    print(f"wrote {len(QUESTIONS)} prompts to {target}")
    print("next: have a strong model answer them, then train on those answers (see lora_config.yaml)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
