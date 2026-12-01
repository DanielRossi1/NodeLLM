package nodellm.gateway

/** Every numbered entry participates in the count; entries past 3 can never silently disappear. */
fun main() {
    fun text(numbers:List<String>)="Which format?\n"+numbers.joinToString("\n") {"$it. Item $it"}
    check(QuestionPresentation.parse(text(listOf("1","2","3")))!=null)
    for(last in listOf("4","9","10","99","100","10000","0004"))
        check(QuestionPresentation.parse(text(listOf("1","2","3",last)))==null)
    for(size in listOf(4,10,30,100))check(QuestionPresentation.parse(text((1..size).map(Int::toString)))==null)
    for(order in listOf(listOf("1","1","3"),listOf("3","2","1"),listOf("01","2","3")))
        check(QuestionPresentation.parse(text(order))==null)
    check(QuestionPresentation.parse("Which format?\n1) A\n2) B\n3) C\n100) D")==null)
    println("Question list cardinality passed: full numbering, no extra-option truncation, strict order and 3-choice control")
}
