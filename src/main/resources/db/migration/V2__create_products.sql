CREATE TABLE products (
    id              UUID PRIMARY KEY,
    name            VARCHAR(255)   NOT NULL,
    description     TEXT,
    price           NUMERIC(19, 2) NOT NULL CHECK (price >= 0),
    available_stock INTEGER        NOT NULL CHECK (available_stock >= 0),
    created_at      TIMESTAMPTZ    NOT NULL,
    updated_at      TIMESTAMPTZ    NOT NULL
);

CREATE INDEX idx_products_created_at ON products (created_at DESC);
CREATE INDEX idx_products_name ON products (name);
