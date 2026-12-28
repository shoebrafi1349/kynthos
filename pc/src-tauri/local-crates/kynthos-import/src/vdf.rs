//! A small reader for Valve's KeyValues text format (libraryfolders.vdf, appmanifest_*.acf).

/// A value is either text or a block of key/value pairs. Keys may repeat, so a block is a list.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Vdf {
    Text(String),
    Block(Vec<(String, Vdf)>),
}

impl Vdf {
    /// The first child with this key (case-insensitive, as Steam treats keys).
    pub fn get(&self, key: &str) -> Option<&Vdf> {
        match self {
            Vdf::Block(items) => items
                .iter()
                .find(|(k, _)| k.eq_ignore_ascii_case(key))
                .map(|(_, v)| v),
            Vdf::Text(_) => None,
        }
    }

    pub fn text(&self) -> Option<&str> {
        match self {
            Vdf::Text(s) => Some(s),
            Vdf::Block(_) => None,
        }
    }

    /// The text of the child with this key.
    pub fn get_text(&self, key: &str) -> Option<&str> {
        self.get(key).and_then(Vdf::text)
    }

    /// Every child pair, empty for a text value.
    pub fn children(&self) -> &[(String, Vdf)] {
        match self {
            Vdf::Block(items) => items,
            Vdf::Text(_) => &[],
        }
    }
}

#[derive(Debug, PartialEq, Eq)]
enum Token {
    Str(String),
    Open,
    Close,
}

fn tokenize(input: &str) -> Vec<Token> {
    let mut tokens = Vec::new();
    let mut chars = input.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '{' => tokens.push(Token::Open),
            '}' => tokens.push(Token::Close),
            '"' => {
                let mut s = String::new();
                while let Some(ch) = chars.next() {
                    match ch {
                        '"' => break,
                        '\\' => match chars.next() {
                            Some('n') => s.push('\n'),
                            Some('t') => s.push('\t'),
                            Some(other) => s.push(other),
                            None => break,
                        },
                        other => s.push(other),
                    }
                }
                tokens.push(Token::Str(s));
            }
            '/' if chars.peek() == Some(&'/') => {
                // A comment runs to the end of the line.
                for ch in chars.by_ref() {
                    if ch == '\n' {
                        break;
                    }
                }
            }
            _ => {}
        }
    }
    tokens
}

fn parse_block(tokens: &mut std::iter::Peekable<std::vec::IntoIter<Token>>) -> Vec<(String, Vdf)> {
    let mut items = Vec::new();
    while let Some(token) = tokens.next() {
        match token {
            Token::Close => break,
            Token::Open => {}
            Token::Str(key) => match tokens.peek() {
                Some(Token::Open) => {
                    tokens.next();
                    items.push((key, Vdf::Block(parse_block(tokens))));
                }
                Some(Token::Str(_)) => {
                    if let Some(Token::Str(value)) = tokens.next() {
                        items.push((key, Vdf::Text(value)));
                    }
                }
                _ => {}
            },
        }
    }
    items
}

/// Parses a whole file into a block holding its top-level keys. Bad input gives what could be read.
pub fn parse(input: &str) -> Vdf {
    let input = input.trim_start_matches('\u{feff}');
    let mut tokens = tokenize(input).into_iter().peekable();
    Vdf::Block(parse_block(&mut tokens))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_nested_blocks_and_escapes() {
        let v = parse(
            "\"libraryfolders\"\n{\n\t\"0\"\n\t{\n\t\t\"path\"\t\t\"C:\\\\Steam\"\n\t\t\"apps\" { \"1\" \"2\" }\n\t}\n}",
        );
        let lib = v.get("libraryfolders").and_then(|l| l.get("0")).unwrap();
        assert_eq!(lib.get_text("path"), Some("C:\\Steam"));
        assert_eq!(lib.get("apps").unwrap().children().len(), 1);
    }

    #[test]
    fn survives_truncated_input() {
        let v = parse("\"a\" { \"b\" \"c\"");
        assert_eq!(v.get("a").and_then(|a| a.get_text("b")), Some("c"));
    }
}
