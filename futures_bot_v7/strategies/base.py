from abc import ABC, abstractmethod

class Strategy(ABC):
    strategy_id = "base"
    @abstractmethod
    def generate_signal(self, frame, trend_frame=None):
        """Return LONG, SHORT or None from closed candles only."""
        raise NotImplementedError
    @abstractmethod
    def exit_plan(self, frame):
        raise NotImplementedError
