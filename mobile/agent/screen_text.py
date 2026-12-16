"""Read short fields in the Japanese game UI through MaaFramework OCR."""

import re
import unicodedata

from maa.pipeline import JOCR, JRecognitionType


def find_text(session, frame, roi, *, single_line=True, threshold=0.66):
    if frame is None:
        return []
    params = JOCR(roi=roi, only_rec=single_line, threshold=threshold)
    detail = session.context.run_recognition_direct(JRecognitionType.OCR, params, frame)
    return detail.filtered_results if detail and detail.hit else []


def normalized(text):
    folded = unicodedata.normalize("NFKC", text).casefold()
    return re.sub(r"\s+", "", folded)


def read_text(session, frame, roi, *, threshold=0.66):
    result = find_text(session, frame, roi, threshold=threshold)
    return normalized(result[0].text) if len(result) == 1 else ""


def read_integer(session, frame, roi, *, threshold=0.74):
    text = read_text(session, frame, roi, threshold=threshold)
    return int(text) if re.fullmatch(r"[0-9]{1,4}", text) else None
