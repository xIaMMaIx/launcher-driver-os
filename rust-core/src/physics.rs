//! Critically-damped spring physics and gesture recognition in Rust.
//! Runs with zero heap allocations for silky 60fps swiping even on 1GB Android 7.1 units.

pub const PAGE_COUNT: usize = 2;

#[derive(Debug, Clone, Copy)]
pub struct PagerPhysics {
    /// Current horizontal page offset in [0.0, 1.0] (can overscroll slightly during drag).
    pub scroll_x: f32,
    /// Target page index (0, 1).
    pub target_page: usize,
    /// Current velocity in pages/second.
    pub velocity: f32,
    /// Whether user is actively dragging horizontally.
    pub dragging: bool,
}

impl Default for PagerPhysics {
    fn default() -> Self {
        Self {
            scroll_x: 0.0,
            target_page: 0,
            velocity: 0.0,
            dragging: false,
        }
    }
}

impl PagerPhysics {
    pub fn snap_to(&mut self, page: usize) {
        self.target_page = page.min(PAGE_COUNT - 1);
        self.dragging = false;
    }

    #[cfg(test)]
    pub fn jump_immediate(&mut self, page: usize) {
        let p = page.min(PAGE_COUNT - 1);
        self.target_page = p;
        self.scroll_x = p as f32;
        self.velocity = 0.0;
        self.dragging = false;
    }

    pub fn drag_delta(&mut self, delta_pages: f32, dt: f32) {
        self.dragging = true;
        let max_p = (PAGE_COUNT - 1) as f32;
        let mut next = self.scroll_x + delta_pages;
        // Rubber-band resistance past edges [0.0, max_p]
        if next < 0.0 {
            next = self.scroll_x + delta_pages * 0.28;
            if next < -0.22 {
                next = -0.22;
            }
        } else if next > max_p {
            next = self.scroll_x + delta_pages * 0.28;
            if next > max_p + 0.22 {
                next = max_p + 0.22;
            }
        }
        let actual_delta = next - self.scroll_x;
        self.scroll_x = next;
        if dt > 0.0005 {
            let inst_v = actual_delta / dt;
            // Smooth exponential velocity tracker
            self.velocity = self.velocity * 0.55 + inst_v * 0.45;
        }
    }

    pub fn release_drag(&mut self) {
        self.dragging = false;
        let max_idx = (PAGE_COUNT - 1) as isize;
        let mut target = self.scroll_x.round() as isize;

        // Flick velocity threshold (pages/sec)
        if self.velocity > 0.65 {
            target = (self.scroll_x.floor() as isize) + 1;
        } else if self.velocity < -0.65 {
            target = (self.scroll_x.ceil() as isize) - 1;
        }

        self.target_page = target.clamp(0, max_idx) as usize;
    }

    /// Advance spring physics by `dt` seconds. Returns true if still animating.
    pub fn tick(&mut self, dt: f32) -> bool {
        if self.dragging {
            return true;
        }
        let dt = dt.clamp(0.001, 0.05);
        let target = self.target_page as f32;
        let disp = self.scroll_x - target;

        if disp.abs() < 0.0012 && self.velocity.abs() < 0.01 {
            self.scroll_x = target;
            self.velocity = 0.0;
            return false;
        }

        // Critically-damped spring (omega = 15.0 rad/s -> crisp ~240ms settle)
        let omega = 15.0_f32;
        let f = 1.0 + 2.0 * dt * omega;
        let oo = omega * omega;
        let hoo = dt * oo;
        let hhoo = dt * hoo;
        let det_inv = 1.0 / (f + hhoo);
        let det_x = f * self.scroll_x + dt * self.velocity + hhoo * target;
        let det_v = self.velocity + hoo * (target - self.scroll_x);

        self.scroll_x = det_x * det_inv;
        self.velocity = det_v * det_inv;
        true
    }

    pub fn is_settled(&self) -> bool {
        !self.dragging && (self.scroll_x - self.target_page as f32).abs() < 0.005 && self.velocity.abs() < 0.05
    }
}

/// Smooth inertial vertical list scroller for App Drawer, App Picker, and Settings.
#[derive(Debug, Clone, Copy, Default)]
pub struct ListScroller {
    pub scroll_y: f32,
    pub max_scroll: f32,
    pub velocity: f32,
    pub dragging: bool,
}

impl ListScroller {
    pub fn reset(&mut self) {
        self.scroll_y = 0.0;
        self.velocity = 0.0;
        self.dragging = false;
    }

    pub fn drag(&mut self, delta_y: f32, dt: f32) {
        self.dragging = true;
        self.scroll_y = (self.scroll_y - delta_y).clamp(0.0, self.max_scroll.max(0.0));
        if dt > 0.0005 {
            let inst = -delta_y / dt;
            self.velocity = self.velocity * 0.5 + inst * 0.5;
        }
    }

    pub fn release(&mut self) {
        self.dragging = false;
    }

    pub fn tick(&mut self, dt: f32) -> bool {
        if self.dragging {
            return false;
        }
        let dt = dt.clamp(0.001, 0.05);
        if self.velocity.abs() < 8.0 {
            self.velocity = 0.0;
            return false;
        }
        self.scroll_y = (self.scroll_y + self.velocity * dt).clamp(0.0, self.max_scroll.max(0.0));
        // Friction decay
        self.velocity *= (-7.5 * dt).exp();
        if self.scroll_y <= 0.0 || self.scroll_y >= self.max_scroll {
            self.velocity = 0.0;
            return false;
        }
        true
    }
}
