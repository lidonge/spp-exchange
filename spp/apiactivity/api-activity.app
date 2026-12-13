domain apiactivity;
tables entities {
    table API_ACTIVITY_SAMPLES(ActivitySample) {
        primarykey(ActivitySample.holder, ActivitySample.activityKind, ActivitySample.sourceOrder);
    }
}
scope { local {
    query activityTotals using mybatis "mappers/api-activity.xml#findDailyActivity" findDailyActivity;
} }
