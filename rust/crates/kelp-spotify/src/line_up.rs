//! The songs that play one after the other: a list in its order or mixed, and what the
//! user put in between.

use std::collections::VecDeque;

use crate::soloist::protocol::{Command, QueueSource, RepeatMode};

pub struct LineUp<S> {
    list: Vec<S>,
    /// The order in which the list is played, as places in it.
    order: Vec<usize>,
    /// The place in `order`.
    at: usize,
    /// Songs the user put in between.
    queue: VecDeque<S>,
    shuffle: bool,
    repeat: RepeatMode,
    seed: u64,
}

impl<S: Clone> LineUp<S> {
    /// `seed` is for mixing, and can be anything.
    pub fn new(shuffle: bool, seed: u64) -> Self {
        Self {
            list: Vec::new(),
            order: Vec::new(),
            at: 0,
            queue: VecDeque::new(),
            shuffle,
            repeat: RepeatMode::Off,
            seed: seed | 1,
        }
    }

    pub fn shuffle(&self) -> bool {
        self.shuffle
    }

    pub fn repeat(&self) -> RepeatMode {
        self.repeat
    }

    /// Takes a new list, to be played from this place on. What the user put in between
    /// stays.
    pub fn set(&mut self, list: Vec<S>, first: usize) {
        self.list = list;
        self.arrange(first);
    }

    /// Puts the list in order, or mixes it, with this song first.
    fn arrange(&mut self, first: usize) {
        self.order = (0..self.list.len()).collect();
        self.at = first.min(self.list.len().saturating_sub(1));
        if self.shuffle && !self.order.is_empty() {
            self.order.swap(0, self.at);
            self.at = 0;
            for i in (2..self.order.len()).rev() {
                let other = 1 + self.random() as usize % i;
                self.order.swap(i, other);
            }
        }
    }

    /// Good enough to mix songs with (xorshift).
    fn random(&mut self) -> u64 {
        self.seed ^= self.seed << 13;
        self.seed ^= self.seed >> 7;
        self.seed ^= self.seed << 17;
        self.seed
    }

    /// The song that the list is at.
    pub fn current(&self) -> Option<S> {
        self.order.get(self.at).map(|i| self.list[*i].clone())
    }

    pub fn push(&mut self, song: S) {
        self.queue.push_back(song);
    }

    /// Goes to the song that follows. After the last one there is none, and the list is
    /// back at its first.
    pub fn forward(&mut self) -> Option<S> {
        if let Some(song) = self.queue.pop_front() {
            return Some(song);
        }
        if self.at + 1 < self.order.len() {
            self.at += 1;
        } else {
            self.at = 0;
            if self.repeat != RepeatMode::Context {
                return None;
            }
        }
        self.current()
    }

    /// Leaves out this many of the songs that follow.
    pub fn pass_over(&mut self, count: usize) {
        for _ in 0..count.min(self.upcoming().count()) {
            self.forward();
        }
    }

    /// Goes back to the song before, or to the start of the first.
    pub fn back(&mut self) -> Option<S> {
        self.at = self.at.saturating_sub(1);
        self.current()
    }

    pub fn len(&self) -> usize {
        self.list.len() + self.queue.len()
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// Follows the commands for shuffle and repeat.
    pub fn obey(&mut self, command: &Command) {
        match *command {
            Command::SetShuffle { enabled } if enabled != self.shuffle => {
                self.shuffle = enabled;
                let current = self.order.get(self.at).copied().unwrap_or(0);
                self.arrange(current);
            }
            Command::SetRepeatTrack { enabled } => {
                self.repeat = match (enabled, self.repeat) {
                    (true, _) => RepeatMode::Track,
                    (false, RepeatMode::Track) => RepeatMode::Off,
                    (false, other) => other,
                }
            }
            Command::SetRepeatContext { enabled } => {
                self.repeat = match (enabled, self.repeat) {
                    (true, _) => RepeatMode::Context,
                    (false, RepeatMode::Context) => RepeatMode::Off,
                    (false, other) => other,
                }
            }
            _ => {}
        }
    }

    /// What follows, first what the user added.
    pub fn upcoming(&self) -> impl Iterator<Item = (&S, QueueSource)> {
        let queued = self.queue.iter().map(|s| (s, QueueSource::Queue));
        let after = self.order.iter().skip(self.at + 1);
        queued.chain(after.map(|i| (&self.list[*i], QueueSource::Context)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn songs_can_be_passed_over() {
        let mut line = LineUp::new(false, 7);
        line.set(vec![1, 2, 3, 4], 0);
        line.push(9);
        // The third of 9, 2, 3, 4 was pressed.
        line.pass_over(2);
        assert_eq!(line.forward(), Some(3));
        line.pass_over(50);
        assert_eq!(line.current(), Some(4));
    }

    #[test]
    fn the_queue_comes_before_the_list_and_the_list_can_start_again() {
        let mut line = LineUp::new(false, 7);
        line.set(vec![1, 2, 3], 1);
        line.push(9);
        let next: Vec<_> = line.upcoming().map(|(s, _)| *s).collect();
        assert_eq!(next, [9, 3]);
        assert_eq!(
            (line.forward(), line.forward(), line.forward()),
            (Some(9), Some(3), None)
        );
        assert_eq!(line.current(), Some(1));
        line.obey(&Command::SetRepeatContext { enabled: true });
        line.set(vec![1, 2], 1);
        assert_eq!(line.forward(), Some(1));
        assert_eq!(line.back(), Some(1));
    }

    #[test]
    fn mixing_keeps_the_current_song_and_loses_none() {
        let mut line = LineUp::new(false, 99);
        line.set((0..20).collect(), 5);
        line.obey(&Command::SetShuffle { enabled: true });
        assert_eq!(line.current(), Some(5));
        let mut rest: Vec<_> = line.upcoming().map(|(s, _)| *s).collect();
        assert_ne!(rest, (0..20).filter(|n| *n != 5).collect::<Vec<_>>());
        rest.sort_unstable();
        assert_eq!(rest, (0..20).filter(|n| *n != 5).collect::<Vec<_>>());
        line.obey(&Command::SetShuffle { enabled: false });
        assert_eq!(line.forward(), Some(6));
    }
}
