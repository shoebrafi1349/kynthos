//! The repack catalog is gone. Older phones and TVs still ask for the Home and Discover lists,
//! so these routes answer with valid, empty lists instead of an error.

use crate::Shared;
use axum::{Json, Router, routing::get};
use serde::Serialize;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/home", get(home))
        .route("/discover", get(discover))
}

/// The three rows the old Home screen read, all empty now.
#[derive(Serialize)]
pub struct Home {
    popular: Vec<serde_json::Value>,
    newly_added: Vec<serde_json::Value>,
    recently_updated: Vec<serde_json::Value>,
}

async fn home() -> Json<Home> {
    Json(Home {
        popular: Vec::new(),
        newly_added: Vec::new(),
        recently_updated: Vec::new(),
    })
}

async fn discover() -> Json<Vec<serde_json::Value>> {
    Json(Vec::new())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn home_keeps_its_three_rows_so_old_apps_can_parse_it() {
        let value = serde_json::to_value(Home {
            popular: Vec::new(),
            newly_added: Vec::new(),
            recently_updated: Vec::new(),
        })
        .unwrap();
        for row in ["popular", "newly_added", "recently_updated"] {
            assert_eq!(value[row], serde_json::json!([]));
        }
    }
}
