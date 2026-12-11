# Akoma Fitness Studio: Business Questions

Your database is built to answer these questions. Treat **today as 2025-02-28**;
"last month" means February 2025.

## The rule your database must enforce

**A class can never be booked past its capacity.** The database itself must refuse the
booking that would overfill a class; this cannot be left to the application to remember.
The data you were given already contains a class that breaks this rule. Part of your job
is to find it and make it impossible.

## Questions your SQL must answer

1. **How full was each class last month?** For every class session in February, the number
   booked against its capacity, as a percentage. Include sessions nobody booked.
2. **Which trainers are the most booked?** Trainers ranked by bookings in February.
3. **Which members have quietly stopped coming?** Members with no booking in the last
   30 days, including members who have never booked.
4. **A member's booking history, for a disputed charge.** Every booking Kwame Owusu has
   made, with the class, the time, and the plan he was on when he made it.
5. **Which plan was a member on, on a given date?** For example, Yaa Boateng on 2025-02-01.

## Files

- `data/class_bookings.csv`: the bookings export. Each row repeats the member's details,
  the class details and the member's notes.
- `data/plans.csv`: the plans and their prices.
- `data/plan_changes.csv`: the front desk's log of plan changes. The bookings export only
  ever shows a member's current plan.
