from datetime import datetime, timedelta, timezone

class AdaptiveCooldown:
    def __init__(self, base_minutes=20, max_minutes=240):
        if base_minutes <= 0 or max_minutes < base_minutes:
            raise ValueError("Cooldown config khong hop le")
        self.base_minutes, self.max_minutes = base_minutes, max_minutes

    def duration(self, consecutive_losses):
        losses = max(0, int(consecutive_losses))
        # Tang gap doi sau moi lan vuot moc 3 losses; khong tu dong giam duoi baseline.
        multiplier = 2 ** max(0, (losses - 3))
        return min(self.base_minutes * multiplier, self.max_minutes)

    def until(self, consecutive_losses, now=None):
        now = now or datetime.now(timezone.utc)
        return now + timedelta(minutes=self.duration(consecutive_losses))
