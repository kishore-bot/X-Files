//! Static Mermaid flowcharts used in documentation. Unsupported syntax stays a code block.

use std::collections::{HashMap, VecDeque};
use std::fmt::Write as _;

use super::escape;

const WIDTH: i32 = 172;
const GAP: i32 = 30;
const INSET: i32 = 10;
const LINE_HEIGHT: i32 = 17;

#[derive(Clone, Copy)]
enum Direction {
    Right,
    Left,
    Down,
    Up,
}

impl Direction {
    fn horizontal(self) -> bool {
        matches!(self, Self::Left | Self::Right)
    }

    fn reversed(self) -> bool {
        matches!(self, Self::Left | Self::Up)
    }
}

type Edge = (usize, usize);

struct Chart<'a> {
    direction: Direction,
    labels: Vec<&'a str>,
    edges: Vec<Edge>,
}

impl<'a> Chart<'a> {
    fn parse(code: &'a str) -> Option<Self> {
        let mut lines = code
            .lines()
            .map(str::trim)
            .filter(|line| !line.is_empty() && !line.starts_with("%%"));
        let (kind, direction) = lines.next()?.split_once(char::is_whitespace)?;
        if !matches!(kind, "flowchart" | "graph") {
            return None;
        }
        let direction = match direction.trim() {
            "LR" => Direction::Right,
            "RL" => Direction::Left,
            "TD" | "TB" => Direction::Down,
            "BT" => Direction::Up,
            _ => return None,
        };
        let mut chart = Self {
            direction,
            labels: Vec::new(),
            edges: Vec::new(),
        };
        let mut indices = HashMap::new();
        for line in lines {
            let mut previous = None;
            for token in line.trim_end_matches(';').split("-->") {
                let (id, label) = parse_node(token)?;
                let index = *indices.entry(id).or_insert_with(|| {
                    chart.labels.push(id);
                    chart.labels.len() - 1
                });
                if let Some(label) = label {
                    chart.labels[index] = label;
                }
                if let Some(from) = previous {
                    chart.edges.push((from, index));
                }
                previous = Some(index);
                if chart.labels.len() > 40 || chart.edges.len() > 80 {
                    return None;
                }
            }
        }
        (!chart.labels.is_empty()).then_some(chart)
    }

    fn levels(&self) -> Option<Vec<usize>> {
        let count = self.labels.len();
        let mut pending = vec![0; count];
        let mut outgoing = vec![Vec::new(); count];
        for &(from, to) in &self.edges {
            pending[to] += 1;
            outgoing[from].push(to);
        }
        let mut ready: VecDeque<_> = (0..count).filter(|&i| pending[i] == 0).collect();
        let mut levels = vec![0; count];
        let mut visited = 0;
        while let Some(node) = ready.pop_front() {
            visited += 1;
            for &to in &outgoing[node] {
                levels[to] = levels[to].max(levels[node] + 1);
                pending[to] -= 1;
                if pending[to] == 0 {
                    ready.push_back(to);
                }
            }
        }
        (visited == count).then_some(levels)
    }
}

fn parse_node(token: &str) -> Option<(&str, Option<&str>)> {
    let token = token.trim();
    let (id, label) = if let Some((id, label)) = token.split_once('[') {
        let label = label.strip_suffix(']')?.trim();
        let label = if let Some(quoted) = label.strip_prefix('"') {
            quoted.strip_suffix('"')?
        } else {
            label
        };
        if label.is_empty() || label.chars().count() > 110 {
            return None;
        }
        (id, Some(label))
    } else {
        (token, None)
    };
    let id = id.trim();
    (!id.is_empty()
        && id.len() <= 60
        && id.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'_'))
    .then_some((id, label))
}

fn wrap(label: &str) -> Vec<String> {
    let mut lines = vec![String::new()];
    for word in label.split_whitespace() {
        let line = lines.last_mut().expect("at least one label line");
        if line.is_empty() {
            line.push_str(word);
        } else if line.chars().count() + word.chars().count() < 24 {
            line.push(' ');
            line.push_str(word);
        } else {
            lines.push(word.to_owned());
        }
    }
    lines
}

pub(super) fn render(code: &str) -> Option<String> {
    let chart = Chart::parse(code)?;
    let levels = chart.levels()?;
    let mut counts = vec![0; levels.iter().copied().max()? + 1];
    let slots: Vec<i32> = levels
        .iter()
        .map(|&level| {
            let slot = counts[level];
            counts[level] += 1;
            slot
        })
        .collect();
    let labels: Vec<_> = chart.labels.iter().map(|label| wrap(label)).collect();
    let height = labels.iter().map(|lines| lines.len()).max()? as i32 * LINE_HEIGHT + 22;
    let max_slots = *counts.iter().max()?;
    let level_count = counts.len() as i32;
    let horizontal = chart.direction.horizontal();
    let (cols, rows) = if horizontal { (level_count, max_slots) } else { (max_slots, level_count) };
    let canvas_width = 2 * INSET + cols * (WIDTH + GAP) - GAP;
    let canvas_height = 2 * INSET + rows * (height + GAP) - GAP;
    let positions: Vec<_> = levels
        .iter()
        .zip(slots)
        .map(|(&level, slot)| {
            let major = if chart.direction.reversed() {
                level_count - 1 - level as i32
            } else {
                level as i32
            };
            let cross = 2 * slot + max_slots - counts[level];
            let (col, row) = if horizontal { (major * 2, cross) } else { (cross, major * 2) };
            (INSET + col * (WIDTH + GAP) / 2, INSET + row * (height + GAP) / 2)
        })
        .collect();
    let mut svg = format!(
        "<div class=\"flowchart\"><svg viewBox=\"0 0 {canvas_width} {canvas_height}\" width=\"{canvas_width}\" height=\"{canvas_height}\" role=\"img\" aria-label=\"Flowchart\">"
    );
    for (from, to) in chart.edges {
        edge(&mut svg, positions[from], positions[to], chart.direction, height);
    }
    for ((x, y), lines) in positions.into_iter().zip(labels) {
        let _ = write!(
            svg,
            "<rect class=\"flow-node\" x=\"{x}\" y=\"{y}\" width=\"{WIDTH}\" height=\"{height}\" rx=\"6\"/>"
        );
        let mut baseline = y + (height - lines.len() as i32 * LINE_HEIGHT) / 2 + 13;
        for line in lines {
            let _ = write!(
                svg,
                "<text class=\"flow-label\" x=\"{}\" y=\"{baseline}\">{}</text>",
                x + WIDTH / 2,
                escape(&line),
            );
            baseline += LINE_HEIGHT;
        }
    }
    svg.push_str("</svg></div>");
    Some(svg)
}

fn edge(
    out: &mut String,
    (x0, y0): (i32, i32),
    (x1, y1): (i32, i32),
    dir: Direction,
    height: i32,
) {
    let (sx, sy, ex, ey, dx, dy) = match dir {
        Direction::Right => (x0 + WIDTH, y0 + height / 2, x1, y1 + height / 2, 1_i32, 0_i32),
        Direction::Left => (x0, y0 + height / 2, x1 + WIDTH, y1 + height / 2, -1, 0),
        Direction::Down => (x0 + WIDTH / 2, y0 + height, x1 + WIDTH / 2, y1, 0, 1),
        Direction::Up => (x0 + WIDTH / 2, y0, x1 + WIDTH / 2, y1 + height, 0, -1),
    };
    let reach = ((ex - sx).abs() * dx.abs() + (ey - sy).abs() * dy.abs()) / 2;
    let (a, b, c, d) = (sx + reach * dx, sy + reach * dy, ex - reach * dx, ey - reach * dy);
    let (back_x, back_y) = (ex - 8 * dx, ey - 8 * dy);
    let _ = write!(
        out,
        "<path class=\"flow-edge\" d=\"M {sx} {sy} C {a} {b} {c} {d} {ex} {ey}\"/><polygon class=\"flow-arrow\" points=\"{ex},{ey} {},{} {},{}\"/>",
        back_x - 4 * dy, back_y + 4 * dx, back_x + 4 * dy, back_y - 4 * dx,
    );
}
