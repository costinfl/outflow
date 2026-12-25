-- CP8.2: the days of the month money arrives on. They cut time into pay periods in the calendar: each runs from one pay
-- day to the day before the next. A day past a month's end means that month's last day. No rows = calendar months.
CREATE TABLE pay_day (
    household_id bigint NOT NULL REFERENCES household (id),
    day          int NOT NULL CHECK (day BETWEEN 1 AND 31),
    PRIMARY KEY (household_id, day)
);
