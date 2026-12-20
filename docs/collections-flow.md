# Collections data flow

```mermaid
flowchart TD
    UI[UI: bookmark / shelf picker] --> NR[NovelRepository]
    UI --> CR[ComicRepository]
    NR --> SB[savedBookshelves map]
    CR --> CB[comicBookshelves state]
    SB --> GS[GuestStorage JSON in SharedPreferences]
    CB --> GS
    CR --> META[bookmarked comic meta JSON]
    NR --> SYNC[SupabaseSync.pushCollectionItem]
    CR --> SYNC
    SYNC --> CLOUD[(Supabase collections)]
    CLOUD -->|applyCloudCollections| CR
    GS -->|loadBookshelves / loadComicBookshelves| NR
    GS --> CR
```

Target after Room migration:

```mermaid
flowchart TD
    UI[UI] --> NR[NovelRepository]
    UI --> CR[ComicRepository]
    NR --> DAO[BookshelfDao]
    CR --> DAO
    DAO --> ROOM[(Room: bookshelves + saved_items)]
    GS[Legacy JSON] -->|import once| ROOM
    NR --> SYNC[SupabaseSync]
    CR --> SYNC
    SYNC --> CLOUD[(Supabase collections)]
```
