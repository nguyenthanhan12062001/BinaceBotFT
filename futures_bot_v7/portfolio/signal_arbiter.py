from collections import Counter

class SignalArbiter:
    """Khong cong don exposure. Chi chap nhan huong co nhieu vote hon va khong hoa."""
    def resolve(self, signals):
        votes = [s for s in signals.values() if s in ("LONG", "SHORT")]
        counts = Counter(votes)
        if not counts: return None
        if counts.get("LONG", 0) == counts.get("SHORT", 0): return None
        return counts.most_common(1)[0][0]
