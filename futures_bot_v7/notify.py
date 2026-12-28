"""Báo Telegram: đặt TELEGRAM_TOKEN và TELEGRAM_CHAT_ID."""
import logging, os, threading, time, urllib.parse, urllib.request

class TelegramHandler(logging.Handler):
    def __init__(self, token, chat):
        super().__init__()
        self.url, self.chat, self.sent = f"https://api.telegram.org/bot{token}/sendMessage", chat, {}

    def emit(self, record):
        text = record.getMessage()
        if record.levelno < logging.WARNING and not ("MỞ " in text or "ĐÓNG " in text):
            return
        now = time.time()
        if now - self.sent.get(record.msg, 0) < 300 and record.levelno != logging.INFO \
                and "ĐÓNG " not in text:
            return  # chống spam cùng một cảnh báo
        self.sent[record.msg] = now
        threading.Thread(target=self._send, args=(text,), daemon=True).start()

    def _send(self, text):
        try:
            data = urllib.parse.urlencode({"chat_id": self.chat, "text": text[:3500]}).encode()
            urllib.request.urlopen(self.url, data=data, timeout=10).close()
        except Exception:
            pass  # lỗi Telegram không được ảnh hưởng tới bot

def attach_telegram(logger):
    token, chat = os.getenv("TELEGRAM_TOKEN"), os.getenv("TELEGRAM_CHAT_ID")
    if token and chat:
        logger.addHandler(TelegramHandler(token, chat))
