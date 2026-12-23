<?xml version="1.0" encoding="UTF-8"?>
<!--

Part of Teinte https://github.com/oeuvres/teinte
BSD-3-Clause https://opensource.org/licenses/BSD-3-Clause
© 2013 Frederic.Glorieux@fictif.org & LABEX OBVIL
© 2012 Frederic.Glorieux@fictif.org 
© 2010 Frederic.Glorieux@fictif.org & École nationale des chartes
© 2007 Frederic.Glorieux@fictif.org
© 2005 ajlsm.com (Cybertheses)


Different templates shared among the callers
 * metadata
 * internal identifiers (<template name="href">)
 * cross linkink in same file (<template name="id">)
 * mode for links

-->
<xsl:transform version="1.0"
  xmlns="http://www.w3.org/1999/xhtml"
  xmlns:date="http://exslt.org/dates-and-times"
  xmlns:tei="http://www.tei-c.org/ns/1.0"
  xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
  exclude-result-prefixes="tei"
  extension-element-prefixes="date">
  <!-- 
Gobal TEI parameters and variables are divided in different categories
 * parameters set exclusively by the caller, impossible to guess from TEI file
 * parameters with prefered values from TEI file but possible to override when calling
 * constant variables
    -->
  <!-- base href for generated links -->
  <xsl:param name="base"/>
  <!-- Allow to change the extension of generated links -->
  <xsl:param name="_ext">.html</xsl:param>
  <!-- Corpus name passed by caller, used as a body class -->
  <xsl:param name="corpusid"/>
  <!-- If true, output processing instructions for a text indexer consumer -->
  <xsl:param name="index"/>
  <!-- Maybe set by a parent transformation, used here for link resolution -->
  <xsl:param name="mode"/>
  <!-- Path from XML file to xsl applied, useful for browser transformation -->
  <xsl:param name="xslbase">
    <xsl:call-template name="xslbase"/>
  </xsl:param>
  <!-- Generation date, maybe modified by caller -->
  <xsl:param name="date">
    <xsl:if test="function-available('date:date-time')">
      <xsl:value-of select="substring(date:date-time(), 1, 19)"/>
    </xsl:if>
  </xsl:param>
  <!-- Name of file, from the caller -->
  <xsl:param name="filename"/>
  <!-- doc name -->
  <xsl:param name="docid">
    <xsl:choose>
      <!-- filename -->
      <xsl:when test="$filename != ''">
        <xsl:value-of select="$filename"/>
      </xsl:when>
      <xsl:when test="/*/@xml:id != ''">
        <xsl:value-of select="/*/@xml:id"/>
      </xsl:when>
      <xsl:when test="/*/@xml:base != ''">
        <xsl:value-of select="/*/@xml:base"/>
      </xsl:when>
      <xsl:when test="/*/@n != '' and /*/@n != '0'">
        <xsl:value-of select="/*/@n"/>
      </xsl:when>
      <!-- try to generate a significant code from author title -->
      <xsl:otherwise>
        <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt/tei:author[1]">
          <xsl:variable name="author">
            <xsl:choose>
              <xsl:when test="@key != ''">
                <xsl:value-of select="substring-before(concat(substring-before(concat(@key,','), ','), '('), '(')"/>
              </xsl:when>
              <xsl:otherwise>
                <xsl:value-of select="substring-before(concat(., ' '), ' ')"/>
              </xsl:otherwise>
            </xsl:choose>
          </xsl:variable>
          <xsl:value-of select="translate(normalize-space($author), $idfrom, $idto)"/>
          <xsl:text>_</xsl:text>
        </xsl:for-each>
        <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt/tei:title[1]">
          <xsl:variable name="mot1" select="translate(normalize-space(substring-before(concat(., ' '), ' ')), $idfrom, $idto)"/>
          <xsl:variable name="mot2" select="translate(normalize-space(substring-before(concat(substring-after(., ' '), ' '), ' ')), $idfrom, $idto)"/>
          <xsl:choose>
            <xsl:when test="contains(' le la les un une des de ', concat(' ',$mot1,' '))">
              <xsl:value-of select="$mot2"/>
            </xsl:when>
            <xsl:otherwise>
              <xsl:value-of select="$mot1"/>
            </xsl:otherwise>
          </xsl:choose>
        </xsl:for-each>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:param>
  <!-- Reference title -->
  <xsl:param name="doctitle">
    <xsl:call-template name="doctitle"/>
  </xsl:param>
  <!-- Extract the document title from header metadata or a source heading. -->
  <xsl:template name="doctitle">
    <xsl:choose>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:titleStmt/tei:title">
        <xsl:for-each select="/*/tei:teiHeader/tei:fileDesc/tei:titleStmt/tei:title[not(@type) or @type='main']">
          <xsl:if test="position()!=1">. </xsl:if>
          <xsl:apply-templates mode="title"/>
        </xsl:for-each>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblFull/tei:title">
        <xsl:apply-templates mode="title" select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblFull/tei:title[1]/node()"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl/tei:title">
        <xsl:apply-templates mode="title" select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl/tei:title[1]/node()"/>
      </xsl:when>
      <xsl:when test="/*/tei:text/tei:group/tei:head">
        <xsl:apply-templates mode="title" select="/*/tei:text/tei:group/tei:head[1]/node()"/>
      </xsl:when>
      <xsl:when test="/*/tei:text/tei:body/tei:head">
        <xsl:apply-templates mode="title" select="/*/tei:text/tei:body/tei:head[1]/node()"/>
      </xsl:when>
      <xsl:when test="$docid != ''">
        <xsl:copy-of select="$docid"/>
      </xsl:when>
    </xsl:choose>
  </xsl:template>
  <!-- The first author -->
  <xsl:param name="author1">
    <xsl:call-template name="author1"/>
  </xsl:param>
  <!-- Return the key of the first principal contributor or author. -->
  <xsl:template name="author1">
    <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt[1]">
      <xsl:choose>
        <xsl:when test="tei:principal">
          <xsl:apply-templates select="tei:principal[1]" mode="key"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:apply-templates select="tei:author[1]" mode="key"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:template>
  <!-- A byline with multiple authors -->
  <xsl:param name="byline">
    <xsl:choose>
      <xsl:when test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt[tei:author|tei:editor]">
        <xsl:apply-templates select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt" mode="byline"/>
      </xsl:when>
    </xsl:choose>
  </xsl:param>
  <!-- Referenced date -->
  <xsl:param name="docdate">
    <xsl:call-template name="docdate"/>
  </xsl:param>
  <!-- Return the creation year, falling back to the publication year. -->
  <xsl:template name="docdate">
    <xsl:choose>
      <xsl:when test="/*/tei:teiHeader/tei:profileDesc/tei:creation/tei:date[concat(.,@when,@notBefore,@notAfter,@from,@to)!='']">
        <xsl:apply-templates mode="year" select="/*/tei:teiHeader/tei:profileDesc/tei:creation[1]/tei:date[1]"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:copy-of select="$issued"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <xsl:param name="bibl">
    <xsl:call-template name="bibl"/>
  </xsl:param>
  <!-- Render a bibliographic line from supplied references or author, title and year. -->
  <xsl:template name="bibl">
    <xsl:choose>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type = 'html:title']">
        <xsl:apply-templates select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type = 'html:title']/node()"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type = 'zotero']">
        <xsl:apply-templates select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type = 'zotero']/node()"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:if test="$byline != ''">
          <span class="byline">
            <xsl:copy-of select="$byline"/>
          </span>
        </xsl:if>
        <xsl:if test="$doctitle != ''">
          <xsl:text> </xsl:text>
          <em class="title">
            <xsl:copy-of select="$doctitle"/>
          </em>
        </xsl:if>
        <xsl:variable name="year" select="substring($docdate, 1, 4)"/>
        <xsl:if test="string(number($year)) != 'NaN'">
          <xsl:text> </xsl:text>
          <span class="year">
            <xsl:text>(</xsl:text>
            <xsl:value-of select="$year"/>
            <xsl:text>)</xsl:text>
          </span>
        </xsl:if>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Publication date -->
  <xsl:variable name="issued">
    <xsl:choose>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblFull/tei:publicationStmt/tei:date">
        <xsl:apply-templates mode="year" select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblFull[1]/tei:publicationStmt[1]/tei:date[1]"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type='struct']/tei:date">
        <xsl:apply-templates mode="year" select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type='struct'][1]/tei:date[1]"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl/tei:date">
        <xsl:apply-templates mode="year" select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[1]/tei:date[1]"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:date">
        <xsl:apply-templates mode="year" select="/*/tei:teiHeader/tei:fileDesc/tei:publicationStmt[1]/tei:date[1]"/>
      </xsl:when>
    </xsl:choose>
  </xsl:variable>
  <!-- Identifier string (ISBN, URI…) -->
  <xsl:param name="identifier">
    <xsl:choose>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:idno">
        <xsl:value-of select="/*/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:idno"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type='struct']/tei:idno">
        <xsl:value-of select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[@type='struct']/tei:idno"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/*/tei:idno">
        <xsl:value-of select="/*/tei:teiHeader/tei:fileDesc/tei:sourceDesc/*/tei:idno"/>
      </xsl:when>
      <xsl:when test="$docid">
        <xsl:value-of select="$docid"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:message>Identifier ?</xsl:message>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:param>
  <!-- Document language -->
  <xsl:param name="lang">
    <xsl:choose>
      <xsl:when test="/*/@xml:lang">
        <xsl:value-of select="/*/@xml:lang"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:profileDesc/tei:langUsage/@xml:lang">
        <xsl:value-of select="/*/tei:teiHeader/tei:profileDesc/tei:langUsage/@xml:lang"/>
      </xsl:when>
      <xsl:when test="/*/tei:teiHeader/tei:profileDesc/tei:langUsage/tei:language/@ident">
        <xsl:value-of select="/*/tei:teiHeader/tei:profileDesc/tei:langUsage/tei:language/@ident"/>
      </xsl:when>
      <xsl:otherwise>fr</xsl:otherwise>
    </xsl:choose>
  </xsl:param>
  <!-- A separate page for footnotes (used by epub) -->
  <xsl:param name="fnpage"/>
  <!-- A dest folder for graphics (used by epub) -->
  <xsl:param name="images"/>
  <!-- For link resolution in href template, split mode with different dest file -->
  <xsl:variable name="split" select="/.."/>
  <xsl:variable name="split-book" select="false()"/>
  <xsl:variable name="split-boundaries" select="/.."/>
  <xsl:variable name="single-content" select="/*"/>
  <!-- Elements normally unique in a TEI document (identifier generation). -->
  <xsl:variable name="els-unique"> editorialDecl licence projectDesc revisionDesc samplingDecl sourceDesc TEI teiHeader </xsl:variable>
  <!-- A bar of non breaking spaces, used for indentation -->
  <xsl:variable name="nbsp">                                                                                         </xsl:variable>
  <xsl:variable name="cr">
    <xsl:text>&#13;</xsl:text>
  </xsl:variable>
  <xsl:variable name="lf">
    <xsl:text>&#10;</xsl:text>
  </xsl:variable>
  <xsl:variable name="tab">
    <xsl:text>&#9;</xsl:text>
  </xsl:variable>
  <xsl:variable name="apos">"</xsl:variable>
  <!-- Some constants -->
  <xsl:variable name="html5">html5</xsl:variable>
  <xsl:variable name="notblock"> anchor cb figure graphic index lb milestone pb </xsl:variable>
  <!-- What kind of root element to output ? html, nav… -->
  <xsl:param name="root" select="$html"/>
  <xsl:variable name="html">html</xsl:variable>
  <xsl:variable name="article">article</xsl:variable>
  <xsl:variable name="nav">nav</xsl:variable>
  <xsl:variable name="ul">ul</xsl:variable>
  <xsl:variable name="ol">ol</xsl:variable>
  <xsl:variable name="front">front</xsl:variable>
  <xsl:variable name="back">back</xsl:variable>
  <!-- Upper case letters with diactitics, translate("L'État", $uc, $lc) = "l'état" -->
  <xsl:variable name="uc">ABCDEFGHIJKLMNOPQRSTUVWXYZÆŒÇÀÁÂÃÄÅÈÉÊËÌÍÎÏÒÓÔÕÖÙÚÛÜÝ</xsl:variable>
  <!-- Lower case letters with diacritics, for translate() -->
  <xsl:variable name="lc">abcdefghijklmnopqrstuvwxyzæœçàáâãäåèéêëìíîïòóôõöùúûüý</xsl:variable>
  <!-- To produce a normalised id without diacritics translate("Déjà vu, 4", $idfrom, $idto) = "dejavu4"  To produce a normalised id -->
  <xsl:variable name="idfrom">ABCDEFGHIJKLMNOPQRSTUVWXYZÀÂÄÉÈÊÏÎÔÖÛÜÇàâäéèêëïîöôüû_ ,.'’ #</xsl:variable>
  <xsl:variable name="idto">abcdefghijklmnopqrstuvwxyzaaaeeeiioouucaaaeeeeiioouu_</xsl:variable>
  <!-- A key to handle identified elements -->
  <xsl:key match="*" name="id" use="@xml:id"/>
  <!-- A key to count elements by local name. -->
  <xsl:key match="*" name="qname" use="local-name()"/>
  <!-- Emit the nearest inherited language, falling back to the document language. -->
  <xsl:template name="att-lang">
    <xsl:variable name="lang-loc" select="ancestor-or-self::*[@xml:lang][1]/@xml:lang"/>
    <xsl:choose>
      <xsl:when test="$lang-loc != ''">
        <xsl:attribute name="lang">
          <xsl:value-of select="$lang-loc"/>
        </xsl:attribute>
      </xsl:when>
      <xsl:when test="$lang != ''">
        <xsl:attribute name="lang">
          <xsl:value-of select="$lang"/>
        </xsl:attribute>
      </xsl:when>
    </xsl:choose>
  </xsl:template>
  <!-- Extract a year from date attributes or the first four consecutive digits in text. -->
  <xsl:template match="*" mode="year" name="year">
    <xsl:choose>
      <xsl:when test="@when">
        <xsl:value-of select="substring(@when, 1, 4)"/>
      </xsl:when>
      <xsl:when test="@to">
        <xsl:value-of select="substring(@to, 1, 4)"/>
      </xsl:when>
      <xsl:when test="@notAfter">
        <xsl:value-of select="substring(@notAfter, 1, 4)"/>
      </xsl:when>
      <xsl:when test="@notBefore">
        <xsl:value-of select="substring(@notBefore, 1, 4)"/>
      </xsl:when>
      <xsl:when test="@n">
        <xsl:value-of select="substring(@n, 1, 4)"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:variable name="text" select="normalize-space(string(.))"/>
        <!-- Try to find a year -->
        <xsl:variable name="XXXX" select="translate($text,'0123456789', '##########')"/>
        <xsl:choose>
          <xsl:when test="contains($XXXX, '####')">
            <xsl:variable name="pos" select="string-length(substring-before($XXXX,'####')) + 1"/>
            <xsl:value-of select="substring($text, $pos, 4)"/>
          </xsl:when>
        </xsl:choose>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Render a normalized name or key, separating surname and forename where possible. -->
  <xsl:template name="key" match="*" mode="key">
    <xsl:variable name="string">
      <xsl:choose>
        <xsl:when test="@key and normalize-space(@key) != ''">
          <xsl:value-of select="normalize-space(@key)"/>
        </xsl:when>
        <xsl:otherwise>
          <!-- process content to strip notes (but keep typo) -->
          <xsl:apply-templates mode="title"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <!-- Maybe a value in the form : Surname, Firstname (birth, death) -->
    <xsl:variable name="name" select="normalize-space(substring-before(concat(translate($string, ' ', ' '), '('), '('))"/>
    <xsl:choose>
      <xsl:when test="contains($name, ',')">
        <span class="surname">
          <xsl:value-of select="normalize-space(substring-before($name, ','))"/>
        </span>
        <xsl:text>, </xsl:text>
        <xsl:value-of select="normalize-space(substring-after($name, ','))"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:copy-of select="$name"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Compose a hierarchical title from the document and its enclosing sections. -->
  <xsl:template name="titlebranch">
    <xsl:variable name="titlebranch">
      <xsl:for-each select="ancestor-or-self::*">
        <xsl:sort order="descending" select="position()"/>
        <xsl:variable name="branch">
          <xsl:apply-templates mode="title" select="."/>
        </xsl:variable>
        <xsl:choose>
          <xsl:when test="self::tei:TEI"/>
          <xsl:when test="self::tei:text">
            <xsl:if test="position() != 1"> — </xsl:if>
            <xsl:choose>
              <xsl:when test="$bibl">
                <xsl:copy-of select="$bibl"/>
              </xsl:when>
              <xsl:otherwise>
                <xsl:copy-of select="$doctitle"/>
              </xsl:otherwise>
            </xsl:choose>
          </xsl:when>
          <xsl:when test="self::tei:body"/>
          <xsl:otherwise>
            <xsl:if test="position() != 1"> — </xsl:if>
            <xsl:copy-of select="$branch"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </xsl:variable>
    <xsl:value-of select="normalize-space($titlebranch)"/>
  </xsl:template>
  <!-- 
    Is given an element and defines whether or not this element is to be rendered inline. 
    A named XSLT 1.0 template returns a result tree fragment, not an XPath boolean.
    
    $inline != '' => is inline
    $inline = '' => is block
    
    BAD tests 
    ($inline = true()) => always true
    not($inline) => always false

  -->
  <xsl:template name="tei:isInline">
    <xsl:param name="element" select="."/>
    <xsl:choose>
      <xsl:when test="count($element) = 0">true</xsl:when>
      <xsl:otherwise>
        <xsl:for-each select="$element">
          <xsl:choose>
            <!-- mixed content -->
            <xsl:when test="../text()[normalize-space(.) != '']">true</xsl:when>
            <!-- Children of <div>, block -->
            <xsl:when test="parent::tei:div"/>
            <!-- Block siblings or a quotation in a table cell. -->
            <xsl:when test="
              ../tei:p
              or ../tei:l
              or ../tei:lg
              or ../tei:list
              or ../tei:table
              or (parent::tei:cell and self::tei:quote)
            "/>
            <!-- In running text, except for notes. -->
            <xsl:when test="
              not(self::tei:note)
              and (
                ancestor::tei:p
                or ancestor::tei:l
                or ancestor::tei:bibl
              )
            ">true</xsl:when>
            <xsl:when test="
              parent::tei:titlePage
              or parent::tei:body
              or parent::tei:front
              or parent::tei:back
              or parent::tei:list
              or parent::tei:figure
              or self::tei:body
              or self::tei:front
              or self::tei:back
            "/>
            <xsl:when test="
              not(self::*)
              or parent::tei:bibl/parent::tei:q
              or (contains(@rend,'inline') and not(tei:p or tei:l))
            ">true</xsl:when>
            <xsl:when test="
              self::tei:note[@place='display']
              or self::tei:note[@place='block']
            "/>
            <!-- Notes have their own policy, before generic display and child tests. -->
            <xsl:when test="self::tei:note">true</xsl:when>
            <xsl:when test="
              contains(@rend,'display')
              or contains(@rend,'block')
              or @type='display'
              or @type='block'
              or tei:table
              or tei:figure
              or tei:list
              or tei:lg
              or tei:q/tei:l
              or tei:l
              or tei:p
              or tei:biblStruct
              or tei:sp
              or tei:floatingText
            "/>
            <xsl:when test="self::tei:cit[not(@rend)]">true</xsl:when>
            <!-- Preserve legacy citation classification until its callers are tested. -->
            <xsl:when test="
              parent::tei:cit[contains(@rend,'display')]
              or (parent::tei:cit and (tei:p or tei:l))
              or (parent::tei:cit and parent::cit/tei:bibl)
            "/>
            <!-- Elements normally rendered inline, unless an earlier context rule applies. -->
            <xsl:when test="
              (self::tei:docAuthor and parent::tei:byline)
              or self::tei:abbr
              or self::tei:affiliation
              or self::tei:altIdentifier
              or self::tei:analytic
              or self::tei:add
              or self::tei:am
              or self::tei:att
              or self::tei:author
              or (self::tei:bibl and not(parent::tei:listBibl))
              or self::tei:biblScope
              or self::tei:br
              or self::tei:byline
              or self::tei:c
              or self::tei:caesura
              or self::tei:choice
              or self::tei:code
              or self::tei:collection
              or self::tei:country
              or self::tei:damage
              or self::tei:date
              or self::tei:del
              or self::tei:depth
              or self::tei:dim
              or self::tei:dimensions
              or self::tei:editor
              or self::tei:editionStmt
              or self::tei:emph
              or self::tei:ex
              or self::tei:expan
              or self::tei:figure[@place='inline']
            ">true</xsl:when>
            <xsl:when test="
              self::tei:figure
              or self::tei:floatingText
            "/>
            <xsl:when test="
              self::tei:foreign
              or self::tei:forename
              or self::tei:g
              or self::tei:gap
              or self::tei:genName
              or self::tei:geogName
              or self::tei:gi
              or self::tei:gloss
              or self::tei:graphic
              or self::tei:media
              or self::tei:height
              or self::tei:ident
              or self::tei:idno
              or self::tei:imprint
              or self::tei:institution
            ">true</xsl:when>
            <xsl:when test="self::tei:label[parent::tei:list]"/>
            <!-- Preserve legacy page-break classification until its callers are tested. -->
            <xsl:when test="
              self::tei:label
              or self::tei:locus
              or self::tei:mentioned
              or self::tei:monogr
              or self::tei:series
              or self::tei:msName
              or self::tei:name
              or self::tei:num
              or self::tei:orgName
              or self::tei:orig
              or self::tei:origDate
              or self::tei:origPlace
              or self::tei:pc
              or self::tei:persName
              or self::tei:placeName
              or self::tei:ptr
              or self::tei:publisher
              or self::tei:pubPlace
              or self::tei:lb
              or self::pb
            ">true</xsl:when>
            <xsl:when test="self::tei:quote and tei:lb"/>
            <xsl:when test="
              self::tei:q
              or self::tei:quote
              or self::tei:ref
              or self::tei:region
              or self::tei:repository
              or self::tei:roleName
              or self::tei:rubric
              or self::tei:rs
              or self::tei:said
              or self::tei:seg
              or self::tei:sic
              or self::tei:settlement
              or self::tei:soCalled
              or self::tei:summary
              or self::tei:supplied
              or self::tei:surname
              or self::tei:tag
              or self::tei:term
              or self::tei:textLang
              or self::tei:title
              or self::tei:unclear
              or self::tei:val
              or self::tei:width
              or self::tei:dynamicContent
            ">true</xsl:when>
            <!-- For unclassified elements, inherit the parent context; paragraphs stop recursion. -->
            <xsl:when test="not(self::tei:p)">
              <xsl:call-template name="tei:isInline">
                <xsl:with-param name="element" select=".."/>
              </xsl:call-template>
            </xsl:when>
          </xsl:choose>
        </xsl:for-each>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Return the chain of section titles, excluding document and body wrappers. -->
  <xsl:template name="analytic">
    <xsl:for-each select="ancestor-or-self::*[not(self::tei:TEI)][not(self::tei:text)][not(self::tei:body)]">
      <xsl:if test="position() != 1"> — </xsl:if>
      <xsl:apply-templates select="." mode="title"/>
    </xsl:for-each>
  </xsl:template>
  <!-- Return the page range from the first and last descendant page breaks. -->
  <xsl:template name="pages">
    <xsl:variable name="pb" select=".//tei:pb"/>
    <xsl:if test="$pb">
      <xsl:text>p. </xsl:text>
      <xsl:value-of select="$pb[1]/@n"/>
      <xsl:variable name="last" select="$pb[position() != 1][position() = last()]/@n"/>
      <xsl:if test="$last &gt; 1">
        <xsl:text>-</xsl:text>
        <xsl:value-of select="$last"/>
      </xsl:if>
    </xsl:if>
  </xsl:template>
  <!-- Dispatch identifier generation for the current node through mode id. -->
  <xsl:template name="id">
    <xsl:apply-templates select="." mode="id"/>
  </xsl:template>
  <!-- Generate a heading anchor from its rendered title. -->
  <xsl:template match="tei:head" mode="id">
    <xsl:call-template name="slugify">
      <xsl:with-param name="text">
        <xsl:apply-templates select="." mode="title"/>
      </xsl:with-param>
    </xsl:call-template>
  </xsl:template>
  <!-- 
  Generate a slug from the content of an heading.
  If the string provided exceed 50 chars, the slug is truncated at the end of the last word containing the 50st char.
  
  Ex input: § 9. La surestimation du petit côté et la sous-estimation du grand côté du trapèze.
    output: #_9-la-surestimation-du-petit-cote-et-la-sous-estimation
  -->
  <!-- Generate a URL-friendly slug from a title, truncated at a word boundary. -->
  <xsl:template name="slugify">
    <xsl:param name="text"/>
    <xsl:variable name="max-length" select="50"/>
    <xsl:variable name="slugfrom">ABCDEFGHIJKLMNOPQRSTUVWXYZÀÂÄÇÉÈÊÏÎÔÖÛÜàâäçéèêëïîöôüû_-#'’, ;:.?!«»““"§</xsl:variable>
    <xsl:variable name="slugto">abcdefghijklmnopqrstuvwxyzaaaceeeiioouuaaaceeeeiioouu                 </xsl:variable>
    <!-- Lowercase, remove accents, replace delimiters with spaces, in one translate() -->
    <xsl:variable name="lc" select="normalize-space(translate($text, $slugfrom, $slugto))"/>
    <!-- Truncate string before the expensive template of next step -->
    <xsl:variable name="truncate">
      <xsl:value-of select="substring($lc, 1, $max-length)"/>
      <!-- avoid word broken by max-length, take letters before the first delimiter after max-length -->
      <xsl:value-of select="substring-before(concat(substring($lc, $max-length + 1), ' '), ' ')"/>
    </xsl:variable>
    <!-- Strip non slug chars -->
    <xsl:variable name="strip">
      <xsl:call-template name="strip-non-alphanum">
        <xsl:with-param name="text" select="$truncate"/>
      </xsl:call-template>
    </xsl:variable>
    <!-- Last collapse whitespace  -->
    <xsl:variable name="norm" select="normalize-space($strip)"/>
    <!-- Hyphenate spaces -->
    <xsl:variable name="hyphens" select="translate($norm, ' ', '-')"/>
    <!-- Avoid id starting by a number -->
    <xsl:if test="contains('0123456789-', substring($hyphens, 1, 1))">_</xsl:if>
    <xsl:value-of select="$hyphens"/>
  </xsl:template>
  <!-- Retain lowercase ASCII letters, digits, hyphens and spaces; expand supported ligatures. -->
  <xsl:template name="strip-non-alphanum">
    <xsl:param name="text"/>
    <xsl:if test="string-length($text) != 0">
      <xsl:variable name="c" select="substring($text, 1, 1)"/>
      <xsl:choose>
        <xsl:when test="$c = 'æ' or $c = 'Æ'">ae</xsl:when>
        <xsl:when test="$c = 'œ' or $c = 'Œ'">oe</xsl:when>
        <xsl:when test="contains('abcdefghijklmnopqrstuvwxyz1234567890- ', $c)">
          <xsl:value-of select="$c"/>
        </xsl:when>
      </xsl:choose>
      <xsl:call-template name="strip-non-alphanum">
        <xsl:with-param name="text" select="substring($text, 2)"/>
      </xsl:call-template>
    </xsl:if>
  </xsl:template>
  <!-- Generate a note identifier with the block-note or footnote prefix. -->
  <xsl:template match="tei:note" mode="id">
    <xsl:choose>
      <!-- blocknote -->
      <xsl:when test="parent::tei:app or parent::tei:back or parent::tei:div or parent::tei:div1 or parent::tei:div2 or parent::tei:div3 or parent::tei:front or parent::tei:notesStmt or parent::tei:sp">
        <xsl:text>note</xsl:text>
        <xsl:apply-templates select="." mode="n"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:text>fn</xsl:text>
        <xsl:apply-templates select="." mode="n"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Use the explicit person identifier or generate a numbered fallback. -->
  <xsl:template match="tei:persName" mode="id">
    <xsl:variable name="id0"> '":,; /\</xsl:variable>
    <xsl:choose>
      <xsl:when test="@xml:id">
        <xsl:value-of select="translate(@xml:id, $id0, '')"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:text>pers</xsl:text>
          <xsl:number level="any"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Use an explicit identifier or derive one from the element and its position. -->
  <xsl:template match="*" mode="id">
    <xsl:param name="prefix"/>
    <xsl:param name="suffix"/>
    <xsl:variable name="id0"> '":,; /\</xsl:variable>
    <xsl:value-of select="$prefix"/>
    <xsl:choose>
      <xsl:when test="@xml:id">
        <xsl:value-of select="translate(@xml:id, $id0, '')"/>
      </xsl:when>
      <xsl:when test="@id">
        <xsl:value-of select="translate(@id, $id0, '')"/>
      </xsl:when>
      <xsl:when test="/tei:TEI/tei:text/tei:front and count(.|/tei:TEI/tei:text/tei:front)=1">front</xsl:when>
      <xsl:when test="@type = 'act'">
        <xsl:number format="I" count="tei:*[@type='act']"/>
      </xsl:when>
      <xsl:when test="@type = 'scene'">
        <xsl:for-each select="parent::*[1]">
          <xsl:call-template name="id"/>
        </xsl:for-each>
        <xsl:number format="01"/>
      </xsl:when>
      <xsl:when test="self::tei:sp">
        <xsl:for-each select="parent::*[1]">
          <xsl:call-template name="id"/>
        </xsl:for-each>
        <xsl:text>-</xsl:text>
        <xsl:number format="1"/>
      </xsl:when>
      <xsl:when test="parent::*/@type = 'act'">
        <xsl:for-each select="parent::*[1]">
          <xsl:call-template name="id"/>
        </xsl:for-each>
        <xsl:number format="01"/>
      </xsl:when>
      <xsl:when test="self::tei:listPerson and @type = 'configuration'">
        <xsl:text>conf</xsl:text>
        <xsl:number count="tei:listPerson[@type='configuration']" level="any"/>
      </xsl:when>
      <xsl:when test="not(ancestor::tei:group) and (self::tei:div or starts-with(local-name(), 'div'))">
        <xsl:choose>
          <xsl:when test="ancestor::tei:body">s</xsl:when>
          <xsl:when test="ancestor::tei:front">front</xsl:when>
          <xsl:when test="ancestor::tei:back">back</xsl:when>
        </xsl:choose>
        <xsl:number count="tei:div|tei:div1|tei:div2|tei:div3|tei:div4|tei:div5|tei:div6|tei:div7" format="1-1" level="multiple"/>
      </xsl:when>
      <!-- index.html page -->
      <xsl:when test="/tei:TEI/tei:text and count(.|/tei:TEI/tei:text)=1">index</xsl:when>
      <!-- root element -->
      <xsl:when test="count(.. | /*) = 1">
        <xsl:value-of select="local-name()"/>
      </xsl:when>
      <!-- Groups of texts -->
      <xsl:when test="self::tei:group">
        <xsl:value-of select="local-name()"/>
        <xsl:number format="-1-1" from="/*/tei:text/tei:group" level="multiple"/>
      </xsl:when>
      <!-- Unique element in document  -->
      <xsl:when test="contains($els-unique, concat(' ', local-name(), ' '))">
        <xsl:value-of select="local-name()"/>
      </xsl:when>
      <xsl:when test="self::tei:pb">
        <xsl:choose>
          <xsl:when test="contains('0123456789IVXDCM', substring(@n,1,1))">
            <xsl:text>pb</xsl:text>
            <xsl:value-of select="normalize-space(translate(@n, $id0, ''))"/>
          </xsl:when>
          <xsl:when test="@n != ''">
            <xsl:value-of select="normalize-space(translate(@n, $id0, ''))"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:text>p</xsl:text>
            <xsl:number level="any"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:when>
      <xsl:when test="self::tei:figure">
        <xsl:text>fig</xsl:text>
        <xsl:number level="any"/>
      </xsl:when>
      <xsl:when test="self::tei:graphic">
        <xsl:text>img</xsl:text>
        <xsl:number level="any"/>
      </xsl:when>
      <!-- Default -->
      <xsl:otherwise>
        <xsl:value-of select="local-name()"/>
        <xsl:if test="count(key('qname', local-name())) &gt; 1">
          <xsl:number level="any"/>
        </xsl:if>
      </xsl:otherwise>
    </xsl:choose>
    <xsl:value-of select="$suffix"/>
  </xsl:template>
  <!-- Dispatch numbering for the current node through mode n. -->
  <xsl:template name="n">
    <xsl:apply-templates select="." mode="n"/>
  </xsl:template>
  <!-- Prefer an explicit number; otherwise derive a structural or sequential number. -->
  <xsl:template match="node()" mode="n">
    <xsl:variable name="id" select="translate((@xml:id | @id), 'abcdefghijklmnopqrstuvwxyz', '')"/>
    <xsl:choose>
      <xsl:when test="@n">
        <xsl:value-of select="@n"/>
      </xsl:when>
      <!-- hierarchical numbering of sections -->
      <xsl:when test="self::tei:div">
        <xsl:number format="1-1" level="multiple"/>
      </xsl:when>
      <xsl:when test="self::tei:div0 or self::tei:div1 or self::tei:div2 or self::tei:div3 or self::tei:div4 or self::tei:div5 or self::tei:div6 or self::tei:div7">
        <xsl:number count="tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6 | tei:div7" format="1-1" level="multiple"/>
      </xsl:when>
      <xsl:when test="number($id)">
        <xsl:value-of select="$id"/>
      </xsl:when>
      <!-- textes non identifiés (ou numérotés) -->
      <xsl:when test="self::tei:text and ancestor::tei:group">
        <xsl:number from="tei:text/tei:group" level="any"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:number from="/*/tei:text/tei:body | /*/tei:text/tei:front | /*/tei:text/tei:back" level="any"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Use the TEI element identifier as the documentation title. -->
  <xsl:template match="tei:elementSpec" mode="title">
    <xsl:value-of select="@ident"/>
  </xsl:template>
  <!-- Convert a pipe-delimited string to a comma-separated list. -->
  <xsl:template name="pipe-comma">
    <xsl:param name="text" select="."/>
    <xsl:choose>
      <xsl:when test="normalize-space($text)=''"/>
      <xsl:when test="contains($text, '|')">
        <xsl:value-of select="normalize-space(substring-before($text, '|'))"/>
        <xsl:text>, </xsl:text>
        <xsl:call-template name="pipe-comma">
          <xsl:with-param name="text" select="substring-after($text, '|')"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <xsl:value-of select="normalize-space($text)"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Extract a section title using the established priority of headings and metadata. -->
  <xsl:template match="tei:back | tei:body | tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6 | tei:div7 | tei:front | tei:group | tei:TEI | tei:text | tei:titlePage" mode="title" name="title">
    <xsl:choose>
      <!-- Short title, not displayed -->
      <xsl:when test="tei:index[@indexName='head'][@n != '']">
        <xsl:value-of select="tei:index[@indexName='head'][@n != '']/@n"/>
      </xsl:when>
      <xsl:when test="tei:index/tei:term[@type='head']">
        <xsl:apply-templates mode="title" select="(tei:index/tei:term[@type='head'])[1]"/>
      </xsl:when>
      <xsl:when test="self::tei:titlePage">
        <xsl:apply-templates select="(tei:docTitle/tei:titlePart | tei:titlePart)[1]" mode="title"/>
      </xsl:when>
      <xsl:when test="tei:head[not(@type='sub')][not(@type='subtitle')][not(@type='kicker')]">
        <xsl:for-each select="tei:head[not(@type='sub')][not(@type='subtitle')]">
          <xsl:apply-templates mode="title" select="."/>
          <xsl:if test="position() != last()">
            <xsl:variable name="norm" select="normalize-space(.)"/>
            <xsl:if test="translate(substring($norm, string-length($norm)), '.;:?!»', '') != ''">.</xsl:if>
            <xsl:text> </xsl:text>
          </xsl:if>
        </xsl:for-each>
      </xsl:when>
      <!-- Title of a text or body, preferring its own heading. -->
      <xsl:when test="self::tei:text or self::tei:body ">
        <xsl:choose>
          <xsl:when test="tei:body/tei:head">
            <xsl:apply-templates mode="title" select="tei:body/tei:head[1]"/>
          </xsl:when>
          <xsl:when test="tei:front/tei:head">
            <xsl:apply-templates mode="title" select="tei:front/tei:head[1]"/>
          </xsl:when>
          <xsl:when test="not(ancestor::tei:group)">
            <xsl:copy-of select="$doctitle"/>
          </xsl:when>
          <xsl:when test="tei:front/tei:titlePage">
            <xsl:apply-templates mode="title" select="(.//tei:front/tei:titlePage[1]/tei:docTitle[1]/tei:titlePart[1] | .//tei:front/tei:titlePage[1]/tei:titlePart[1])[1]"/>
          </xsl:when>
        </xsl:choose>
      </xsl:when>
      <xsl:when test="tei:docTitle">
        <xsl:apply-templates mode="title" select="tei:docTitle[1]/tei:titlePart[1]"/>
      </xsl:when>
      <!-- a date as a title (ex, acte) -->
      <xsl:when test="tei:docDate">
        <xsl:apply-templates mode="title" select="tei:docDate[1]"/>
      </xsl:when>
      <!-- A <text> ? -->
      <xsl:when test="tei:front/tei:titlePage">
        <xsl:apply-templates mode="title" select="tei:front/tei:titlePage"/>
      </xsl:when>
      <!-- /TEI/text ? -->
      <xsl:when test="../tei:teiHeader">
        <xsl:apply-templates mode="title" select="../tei:teiHeader"/>
      </xsl:when>
      <!-- Après front, supposé plus affichable qu'un teiHeader -->
      <xsl:when test="tei:teiHeader">
        <xsl:apply-templates mode="title" select="tei:teiHeader"/>
      </xsl:when>
      <xsl:when test="tei:dateline">
        <xsl:apply-templates mode="title" select="tei:dateline"/>
      </xsl:when>
      <xsl:when test="@n">
        <xsl:value-of select="@n"/>
      </xsl:when>
      <xsl:when test="self::tei:front | self::tei:back"/>
      <xsl:otherwise>
        <xsl:number format="I."/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Render a heading, using its enclosing division number when empty. -->
  <xsl:template match="tei:head" mode="title">
    <xsl:variable name="html">
      <xsl:apply-templates mode="title"/>
    </xsl:variable>
    <xsl:choose>
      <xsl:when test="$html = ''">
        <xsl:text>[</xsl:text>
        <xsl:for-each select="ancestor::tei:div[1]">
          <xsl:call-template name="n"/>
        </xsl:for-each>
        <xsl:text>]</xsl:text>
      </xsl:when>
      <xsl:otherwise>
        <xsl:copy-of select="$html"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Render the title-page title component in title mode. -->
  <xsl:template match="tei:titlePart" mode="title">
    <xsl:apply-templates mode="title"/>
  </xsl:template>
  <!-- Exclude notes and index entries from extracted titles. -->
  <xsl:template match="tei:note | tei:index" mode="title"/>
  <!-- Keep a word separator in place of a page break in a title. -->
  <xsl:template match="tei:pb" mode="title">
    <xsl:text> </xsl:text>
  </xsl:template>
  <!-- Normalize title text while preserving significant boundary spaces. -->
  <xsl:template match="text()" mode="title">
    <xsl:variable name="text" select="."/>
    <xsl:if test="translate(substring($text, 1,1), concat(' ', $lf, $cr, $tab), '') = ''">
      <xsl:text> </xsl:text>
    </xsl:if>
    <xsl:value-of select="normalize-space($text)"/>
    <xsl:choose>
      <xsl:when test="following-sibling::node()[1][self::tei:lb]"/>
      <xsl:when test="translate(substring($text, string-length($text)), concat(' ', $lf, $cr, $tab), '') = ''">
        <xsl:text> </xsl:text>
      </xsl:when>
    </xsl:choose>
  </xsl:template>
  <!-- Recover preceding verse fragments for the alignment of a continued verse. -->
  <xsl:template name="lspacer">
    <xsl:if test="@part = 'M' or @part = 'm' or @part = 'F' or @part = 'f'  or @part = 'y'  or @part = 'Y'">
      <!-- Rupted verse, get the exact spacer from previous verse -->
      <xsl:apply-templates select="preceding::tei:l[1]" mode="lspacer"/>
    </xsl:if>
  </xsl:template>
  <!-- Choose punctuation between consecutive heading components. -->
  <xsl:template name="head-pun">
    <xsl:param name="prev">
      <xsl:apply-templates/>
    </xsl:param>
    <xsl:param name="next">
      <xsl:value-of select="following-sibling::*[normalize-space(.)!=''][1]"/>
    </xsl:param>
    <xsl:variable name="norm" select="normalize-space($prev)"/>
    <xsl:variable name="lastc" select="substring($norm, string-length($norm))"/>
    <xsl:variable name="nextc" select="substring(normalize-space($next), 1, 1)"/>
    <xsl:choose>
      <xsl:when test="$norm = ''"/>
      <xsl:when test="contains('0123456789', $lastc)">.</xsl:when>
      <xsl:when test="contains('.,; –—-)!?»', $lastc)"/>
      <xsl:when test="contains($lc, $nextc)">,</xsl:when>
      <xsl:otherwise>.</xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Collect the text of preceding fragments of a broken verse. -->
  <xsl:template match="tei:l" mode="lspacer">
    <xsl:variable name="txt">
      <xsl:apply-templates mode="title"/>
    </xsl:variable>
    <xsl:choose>
      <xsl:when test="not(ancestor::tei:body)"/>
      <xsl:when test="@part = 'F'">
        <xsl:apply-templates select="preceding::tei:l[1]" mode="lspacer"/>
        <xsl:value-of select="$txt"/>
        <xsl:text> </xsl:text>
      </xsl:when>
      <xsl:when test="@part = 'M'">
        <xsl:apply-templates select="preceding::tei:l[1]" mode="lspacer"/>
        <xsl:text> </xsl:text>
        <xsl:value-of select="$txt"/>
      </xsl:when>
      <xsl:when test="@part = 'Y'">
        <xsl:apply-templates select="preceding::tei:l[1]" mode="lspacer"/>
        <xsl:value-of select="$txt"/>
        <xsl:text> </xsl:text>
      </xsl:when>
      <xsl:when test="@part = 'I'">
        <xsl:value-of select="$txt"/>
      </xsl:when>
      <!-- No part="I" ? -->
      <xsl:otherwise>
        <xsl:value-of select="$txt"/>
        <xsl:text> </xsl:text>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Convert a line break in a title to context-sensitive punctuation and spacing. -->
  <xsl:template match="tei:lb" mode="title">
    <xsl:variable name="prev" select="preceding-sibling::node()[1]"/>
    <xsl:variable name="next" select="following-sibling::node()[1]"/>
    <xsl:variable name="norm" select="normalize-space( $prev )"/>
    <xsl:variable name="lastchar" select="substring($norm, string-length($norm))"/>
    <xsl:variable name="nextchar" select="substring(normalize-space($next), 1, 1)"/>
    <xsl:choose>
      <xsl:when test="contains(',.;:—–-)?!»&quot;', $lastchar)">
        <xsl:text> </xsl:text>
      </xsl:when>
      <xsl:when test="contains($uc, $nextchar)">
        <xsl:text>. </xsl:text>
      </xsl:when>
      <xsl:when test="not(contains(concat($prev, $next), ','))">
        <xsl:text>, </xsl:text>
      </xsl:when>
      <xsl:otherwise>
        <xsl:text>. </xsl:text>
      </xsl:otherwise>
    </xsl:choose>
    <xsl:text> </xsl:text>
  </xsl:template>
  <!-- Choose the regularized, expanded or corrected reading for a title. -->
  <xsl:template match="tei:choice" mode="title">
    <xsl:choose>
      <xsl:when test="tei:reg">
        <xsl:apply-templates mode="title" select="tei:reg/node()"/>
      </xsl:when>
      <xsl:when test="tei:expan">
        <xsl:apply-templates mode="title" select="tei:expan/node()"/>
      </xsl:when>
      <xsl:when test="tei:corr">
        <xsl:apply-templates mode="title" select="tei:corr/node()"/>
      </xsl:when>
      <xsl:when test="tei:ex">
        <xsl:apply-templates mode="title" select="tei:ex/node()"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Default title rule: recurse through children without adding a wrapper. -->
  <xsl:template match="*" mode="title" priority="-2">
    <xsl:apply-templates mode="title"/>
  </xsl:template>
  <!-- Render a date as text in a title, using the default rendering rules. -->
  <xsl:template match="tei:date | tei:docDate | tei:origDate" mode="title">
    <xsl:variable name="text">
      <xsl:apply-templates select="."/>
    </xsl:variable>
    <xsl:text> </xsl:text>
    <xsl:value-of select="$text"/>
    <xsl:text> </xsl:text>
  </xsl:template>
  <!-- Construct a title from the header author, title and creation date. -->
  <xsl:template match="tei:teiHeader" mode="title">
    <xsl:if test="tei:fileDesc/tei:titleStmt/tei:author">
      <xsl:apply-templates mode="title" select="tei:fileDesc/tei:titleStmt/tei:author[1]"/>
      <xsl:text>. </xsl:text>
    </xsl:if>
    <xsl:apply-templates mode="title" select="tei:fileDesc/tei:titleStmt/tei:title[1]"/>
    <xsl:variable name="date">
      <xsl:apply-templates mode="title" select="tei:profileDesc[1]/tei:creation[1]/tei:date[1]"/>
    </xsl:variable>
    <xsl:if test="normalize-space($date) != ''">
      <xsl:text> (</xsl:text>
      <xsl:value-of select="normalize-space($date)"/>
      <xsl:text>)</xsl:text>
    </xsl:if>
  </xsl:template>
  <!-- Preserve selected typographic highlighting in extracted titles. -->
  <xsl:template match="tei:hi" mode="title">
    <xsl:choose>
      <xsl:when test=". =''"/>
      <!-- si @rend est un nom d'élément HTML -->
      <xsl:when test="contains( ' b big em i s small strike strong sub sup tt u ', concat(' ', @rend, ' '))">
        <xsl:element name="{@rend}" namespace="http://www.w3.org/1999/xhtml">
          <xsl:if test="@type">
            <xsl:attribute name="class">
              <xsl:value-of select="@type"/>
            </xsl:attribute>
          </xsl:if>
          <xsl:apply-templates mode="title"/>
        </xsl:element>
      </xsl:when>
      <!-- sinon appeler le span général -->
      <xsl:otherwise>
        <span class="{@rend}">
          <xsl:apply-templates mode="title"/>
        </span>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Preserve emphasis in extracted titles. -->
  <xsl:template match="tei:emph" mode="title">
    <em>
      <xsl:apply-templates mode="title"/>
    </em>
  </xsl:template>
  <!-- Preserve name and number markup in extracted titles. -->
  <xsl:template match="tei:name | tei:num | tei:surname" mode="title">
    <span class="{local-name()}">
      <xsl:apply-templates mode="title"/>
    </span>
  </xsl:template>
  <!-- Preserve an embedded title as emphasis when it is nonempty. -->
  <xsl:template match="tei:title" mode="title">
    <xsl:variable name="cont">
      <xsl:apply-templates mode="title"/>
    </xsl:variable>
    <xsl:choose>
      <xsl:when test="$cont = ''"/>
      <xsl:otherwise>
        <em class="{local-name()}">
          <xsl:copy-of select="$cont"/>
        </em>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Use the extracted title as the default short label. -->
  <xsl:template match="*" mode="label">
    <xsl:apply-templates mode="title" select="."/>
  </xsl:template>
  <!-- 
    Centralisation of internal links rewriting, to call when current() node is the target.
    This template will choose if link should stay an anchor or will be rewritten according to the split
    policy.
  -->
  <!-- Root document identifier, shared by the output and relative links. -->
  <xsl:template name="book-id">
    <xsl:choose>
      <xsl:when test="/*/@xml:id != ''"><xsl:value-of select="/*/@xml:id"/></xsl:when>
      <xsl:otherwise><xsl:value-of select="$docid"/></xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Identifier of an independently generated chapter (not an anchor). -->
  <xsl:template name="page-id">
    <xsl:choose>
      <xsl:when test="self::tei:TEI or not(parent::node())">
        <xsl:call-template name="book-id"/>
      </xsl:when>
      <xsl:when test="@xml:id != ''"><xsl:value-of select="@xml:id"/></xsl:when>
      <xsl:otherwise>
        <xsl:call-template name="book-id"/>
        <xsl:text>-</xsl:text>
        <xsl:call-template name="id"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Prefer a heading that is actually rendered by the HTML flow. -->
  <xsl:template name="anchor">
    <xsl:param name="id"><xsl:call-template name="id"/></xsl:param>
    <xsl:choose>
      <xsl:when test="tei:head[normalize-space(.) != ''][not(@type = 'kicker' and following-sibling::tei:head)]">
        <xsl:apply-templates select="tei:head[normalize-space(.) != ''][not(@type = 'kicker' and following-sibling::tei:head)][1]" mode="id"/>
      </xsl:when>
      <xsl:otherwise><xsl:value-of select="$id"/></xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="node()" mode="href">
    <xsl:call-template name="href"/>
  </xsl:template>

  <!-- Resolve a target against the actual partition.
       from: current page (optional); omit the file for a local anchor.
       An empty result means that the target is not in the published text. -->
  <xsl:template name="href">
    <xsl:param name="base" select="$base"/>
    <xsl:param name="class"/>
    <xsl:param name="id"><xsl:call-template name="id"/></xsl:param>
    <xsl:param name="anchor"><xsl:call-template name="anchor"><xsl:with-param name="id" select="$id"/></xsl:call-template></xsl:param>
    <xsl:param name="from" select="/.."/>
    <xsl:variable name="page" select="ancestor-or-self::*[count(. | $split) = count($split)][1]"/>
    <xsl:variable name="stop" select="$page/*[count(. | $split-boundaries) = count($split-boundaries)]"/>
    <xsl:variable name="leading" select="$stop/preceding-sibling::node()"/>
    <xsl:choose>
      <!-- Link to the root presentation. -->
      <xsl:when test="self::tei:TEI or not(parent::node())">
        <xsl:value-of select="$base"/>
        <xsl:call-template name="book-id"/>
        <xsl:value-of select="$_ext"/>
      </xsl:when>
      <!-- Single-page rendering. -->
      <xsl:when test="not($split-book)">
        <xsl:if test="ancestor-or-self::*[count(. | $single-content) = count($single-content)] and string($anchor) != ''">
          <xsl:text>#</xsl:text><xsl:value-of select="$anchor"/>
        </xsl:if>
      </xsl:when>
      <!-- A document root is a page, whether or not it has child pages. -->
      <xsl:when test="$page and generate-id() = generate-id($page)">
        <xsl:value-of select="$base"/>
        <xsl:call-template name="page-id"/>
        <xsl:value-of select="$_ext"/>
      </xsl:when>
      <!-- A descendant belongs to the nearest page, provided it is inside
           that page's rendered range. A pure structural branch has no URL. -->
      <xsl:when test="$page and string($anchor) != '' and
        (not($stop) or ancestor-or-self::node()[count(. | $leading) = count($leading)])">
        <xsl:if test="not($from) or generate-id($from) != generate-id($page)">
          <xsl:value-of select="$base"/>
          <xsl:for-each select="$page"><xsl:call-template name="page-id"/></xsl:for-each>
          <xsl:value-of select="$_ext"/>
        </xsl:if>
        <xsl:text>#</xsl:text><xsl:value-of select="$anchor"/>
      </xsl:when>
    </xsl:choose>
  </xsl:template>
  <!-- Determine whether the current paragraph should suppress indentation. -->
  <xsl:template name="noindent">
    <xsl:variable name="rend" select="concat(' ', normalize-space(@rend), ' ')"/>
    <!-- first non space char -->
    <xsl:variable name="firstchar" select="substring(translate(normalize-space(.), ' ', ''), 1, 1)"/>
    <xsl:variable name="firstnode" select="node()[1][normalize-space(.) != '']"/>
    <!-- previous sibling block -->
    <xsl:variable name="prevblock" select="preceding-sibling::*[not(contains($notblock, concat(' ', local-name(), ' ')))][1]"/>
    <xsl:variable name="txt">
      <xsl:apply-templates select="." mode="title"/>
    </xsl:variable>
    <xsl:variable name="len" select="string-length(normalize-space($txt))"/>
    <xsl:choose>
      <!-- force noindent -->
      <xsl:when test="contains($rend, ' noindent ')">noindent</xsl:when>
      <!-- force indent -->
      <xsl:when test="contains($rend, ' indent ')"/>
      <!-- Starting by a label, all the same -->
      <xsl:when test="local-name($firstnode) = 'label'"/>
      <!-- Numbering to display -->
      <xsl:when test="@n != ''">noindent</xsl:when>
      <!-- first char seem a pseudo item, let indent -->
      <xsl:when test="contains('-–—1234567890', $firstchar)"/>
      <!-- theater, first <p> of a series -->
      <xsl:when test="name($prevblock) != 'p' and (parent::tei:sp or parent::tei:quote)">noindent</xsl:when>
      <!-- first <p> of a series, smaller than 2 “line”, let indent -->
      <xsl:when test="not($prevblock) and $len &lt; 80"/>
      <!-- first <p> of a series (> 2 lines), noindent -->
      <xsl:when test="not($prevblock)">noindent</xsl:when>
      <!-- if preceded by an empty <p> -->
      <xsl:when test="name($prevblock) = 'p' and normalize-space($prevblock)=''">noindent</xsl:when>
      <!-- if preceded by not <p> -->
      <xsl:when test="name($prevblock) != 'p' and not(parent::tei:item)">noindent</xsl:when>
      <!-- this para is center or right align -->
      <xsl:when test="contains($rend, ' center ') or contains($rend, ' right ')">noindent</xsl:when>
      <!-- prev block (maybe <p>) is center or right align -->
      <xsl:when test="contains($prevblock/@rend, 'right')  or contains($prevblock/@rend, 'center')">noindent</xsl:when>
    </xsl:choose>
  </xsl:template>
  <!-- Derive the stylesheet directory from the XML stylesheet processing instruction. -->
  <xsl:template name="xslbase">
    <xsl:param name="path" select="/processing-instruction('xml-stylesheet')[contains(., '.xsl')]"/>
    <xsl:choose>
      <xsl:when test="contains($path, 'href=&quot;')">
        <xsl:call-template name="xslbase">
          <xsl:with-param name="path" select="substring-after($path, 'href=&quot;')"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:when test="contains($path, '&quot;')">
        <xsl:variable name="p" select="substring-before($path, '&quot;')"/>
        <xsl:choose>
          <xsl:when test="not(contains($p, '/')) and not(contains($p, '\'))">./</xsl:when>
          <xsl:otherwise>
            <xsl:call-template name="xslbase">
              <xsl:with-param name="path" select="$p"/>
            </xsl:call-template>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:when>
      <!-- Absolute, do nothing -->
      <xsl:when test="starts-with($path, 'http')"/>
      <!-- cut beforer quote -->
      <xsl:when test="contains($path, '/')">
        <xsl:value-of select="substring-before($path, '/')"/>
        <xsl:text>/</xsl:text>
        <xsl:call-template name="xslbase">
          <xsl:with-param name="path" select="substring-after($path, '/')"/>
        </xsl:call-template>
      </xsl:when>
      <!-- win centric -->
      <xsl:when test="contains($path, '\')">
        <xsl:value-of select="substring-before($path, '\')"/>
        <xsl:text>/</xsl:text>
        <xsl:call-template name="xslbase">
          <xsl:with-param name="path" select="substring-after($path, '\')"/>
        </xsl:call-template>
      </xsl:when>
    </xsl:choose>
  </xsl:template>
  <!-- Replace all occurrences of a nonempty substring recursively. -->
  <xsl:template name="replace">
    <xsl:param name="text"/>
    <xsl:param name="search"/>
    <xsl:param name="replace"/>
    <xsl:choose>
      <xsl:when test="$search != '' and contains($text,$search)">
        <xsl:value-of select="substring-before($text,$search)"/>
        <xsl:value-of select="$replace"/>
        <xsl:call-template name="replace">
          <xsl:with-param name="text" select="substring-after($text,$search)"/>
          <xsl:with-param name="search" select="$search"/>
          <xsl:with-param name="replace" select="$replace"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <xsl:value-of select="$text"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Infer or normalize TEI date attributes from date ranges or textual dates. -->
  <xsl:template name="date">
    <!-- arondir dates inventées -->
    <xsl:choose>
      <!-- déjà des attributs -->
      <xsl:when test="@notBefore and @notAfter and @notAfter=@notBefore">
        <xsl:attribute name="when">
          <xsl:value-of select="@notAfter"/>
        </xsl:attribute>
      </xsl:when>
      <!-- notBefore="1200-09-01" notAfter="1200-09-30" -->
      <xsl:when test="substring(@notBefore, 8, 3) = '-01' and contains('-30-31-28', substring(@notAfter, 8, 3))">
        <xsl:attribute name="when">
          <xsl:value-of select="substring(@notBefore, 1, 7)"/>
        </xsl:attribute>
      </xsl:when>
      <xsl:when test="@notBefore|@notAfter|@when">
        <xsl:copy-of select="@*"/>
      </xsl:when>
      <xsl:when test="contains(., ')(')">
        </xsl:when>
      <!-- que des chiffres, année ? -->
      <xsl:when test="translate(., '()1234567890.', '') = ''">
        <xsl:attribute name="when">
          <xsl:value-of select="translate(., '(). ', '')"/>
        </xsl:attribute>
      </xsl:when>
      <!-- date simple -->
      <xsl:when test="starts-with(., '(Vers')">
        <xsl:attribute name="when">
          <xsl:value-of select="translate(., '(Vers) ', '')"/>
        </xsl:attribute>
      </xsl:when>
      <!-- date simple -->
      <xsl:when test="starts-with(., '(Avant')">
        <xsl:attribute name="notAfter">
          <xsl:value-of select="translate(., '(Avant) ', '')"/>
        </xsl:attribute>
      </xsl:when>
      <!-- date simple -->
      <xsl:when test="starts-with(., '(Après')">
        <xsl:attribute name="notBefore">
          <xsl:value-of select="translate(., '(Après) ', '')"/>
        </xsl:attribute>
      </xsl:when>
      <!-- période -->
      <xsl:when test="starts-with(., '(Entre')">
        <xsl:attribute name="notBefore">
          <xsl:value-of select="substring-before(substring-after(., 'Entre '), ' ')"/>
        </xsl:attribute>
        <xsl:attribute name="notAfter">
          <xsl:value-of select="translate( substring-before(substring-after(., 'et '), ')') , '(). ', '')"/>
        </xsl:attribute>
      </xsl:when>
      <xsl:otherwise>
        </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Produce a readable structural path for debugging. -->
  <xsl:template name="idpath">
    <xsl:for-each select="ancestor-or-self::*">
      <xsl:text>/</xsl:text>
      <xsl:value-of select="name()"/>
      <xsl:if test="count(../*[name()=name(current())]) &gt; 1">
        <xsl:text>[</xsl:text>
        <xsl:number/>
        <xsl:text>]</xsl:text>
      </xsl:if>
    </xsl:for-each>
  </xsl:template>
  <!-- Append a period and space unless the text already ends in punctuation. -->
  <xsl:template name="dot">
    <xsl:param name="current" select="."/>
    <xsl:variable name="lastChar" select="substring($current, string-length($current))"/>
    <xsl:if test="translate($lastChar, '.?!,;:', '') != ''">. </xsl:if>
  </xsl:template>
  <!-- Render a space-separated list of references, resolving known internal anchors. -->
  <xsl:template name="anchors" match="node()|@*" mode="anchors">
    <!-- String to loop on -->
    <xsl:param name="anchors" select="."/>
    <!-- First id of the list -->
    <xsl:variable name="id" select="       substring-before(       concat($anchors, ' ') , ' '       )"/>
    <xsl:choose>
      <!-- nothing more, finish -->
      <xsl:when test="normalize-space($anchors) = ''"/>
      <!-- Is not an anchor (maybe a link ?) -->
      <xsl:when test="not(starts-with($id, '#'))">
        <i class="{local-name()}">
          <xsl:value-of select="$id"/>
        </i>
      </xsl:when>
      <!-- anchor inside the document, build the link, according to the split policy -->
      <xsl:when test="key('id', substring-after($id, '#'))">
        <xsl:text> </xsl:text>
        <xsl:apply-templates select="key('id', substring-after($id, '#'))" mode="a"/>
      </xsl:when>
      <!-- anchor not in document -->
      <xsl:otherwise>
        <i class="{local-name()}">
          <xsl:value-of select="substring-after($id, '#')"/>
        </i>
      </xsl:otherwise>
    </xsl:choose>
    <xsl:variable name="next" select="normalize-space(substring-after($anchors, ' '))"/>
    <xsl:if test="$next != ''">
      <xsl:text> </xsl:text>
      <xsl:call-template name="anchors">
        <xsl:with-param name="anchors" select="$next"/>
      </xsl:call-template>
    </xsl:if>
  </xsl:template>
  <!-- Truncate text at a word boundary and append the requested ellipsis. -->
  <xsl:template name="truncate">
    <xsl:param name="string"/>
    <xsl:param name="len" select="150"/>
    <xsl:param name="ellipsis">…</xsl:param>
    <xsl:choose>
      <xsl:when test="string-length($string) &lt;= $len">
        <xsl:value-of select="$string"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:variable name="substring" select="substring($string, 1, $len)"/>
        <xsl:variable name="before-last-space">
          <xsl:variable name="after-last-space">
            <xsl:call-template name="last-token">
              <xsl:with-param name="string" select="$substring"/>
              <xsl:with-param name="sep" select="' '"/>
            </xsl:call-template>
          </xsl:variable>
          <xsl:value-of select="substring($substring, 1,     string-length($substring) - string-length($after-last-space) - 1)"/>
        </xsl:variable>
        <xsl:call-template name="rtrim-nonletter">
          <xsl:with-param name="string" select="$before-last-space"/>
        </xsl:call-template>
        <xsl:value-of select="$ellipsis"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Return the last token of a string separated by a nonempty delimiter. -->
  <xsl:template name="last-token">
    <xsl:param name="string"/>
    <xsl:param name="sep"/>
    <xsl:choose>
      <xsl:when test="$sep != '' and contains($string, $sep)">
        <xsl:call-template name="last-token">
          <xsl:with-param name="string" select="substring-after($string, $sep)"/>
          <xsl:with-param name="sep" select="$sep"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <xsl:value-of select="$string"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Remove trailing spaces and selected punctuation from a string. -->
  <xsl:template name="rtrim-nonletter">
    <xsl:param name="string"/>
    <xsl:variable name="last" select="substring($string, string-length($string), 1)"/>
    <xsl:choose>
      <xsl:when test="string-length($string) = 0">
      </xsl:when>
      <xsl:when test="contains('  ,.;:!?—–«»&quot;-', $last)">
        <xsl:call-template name="rtrim-nonletter">
          <xsl:with-param name="string" select="substring($string, 1, string-length($string) - 1)"/>
        </xsl:call-template>
      </xsl:when>
      <xsl:otherwise>
        <xsl:value-of select="$string"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Default byline rule: omit unsupported elements. -->
  <xsl:template match="*" mode="byline"/>
  <!-- Extract the byline from the analytic or monographic bibliography component. -->
  <xsl:template match="tei:biblStruct" mode="byline">
    <xsl:choose>
      <xsl:when test="tei:analytic[tei:author|tei:editor]">
        <xsl:apply-templates select="tei:analytic" mode="byline"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="tei:monogr" mode="byline"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Format a short byline: one author, two authors, or first author plus et al. -->
  <xsl:template match="tei:titleStmt | tei:analytic | tei:monogr" mode="byline">
    <xsl:variable name="names" select="tei:author|tei:principal"/>
    <xsl:choose>
      <xsl:when test="not($names)"/>
      <xsl:when test="count($names) = 1">
        <xsl:apply-templates select="$names[1]" mode="byline"/>
      </xsl:when>
      <xsl:when test="count($names) = 2">
        <xsl:apply-templates select="$names[1]" mode="byline"/>
        <xsl:text> &amp; </xsl:text>
        <xsl:apply-templates select="$names[2]" mode="byline"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="$names[1]" mode="byline"/>
        <xsl:text> et al.</xsl:text>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Return the normalized surname or name of a contributor. -->
  <xsl:template match="tei:author|tei:editor" mode="byline">
    <xsl:variable name="name">
      <xsl:choose>
        <xsl:when test="tei:surname">
          <xsl:apply-templates select="tei:surname"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:apply-templates/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:variable>
    <xsl:value-of select="normalize-space($name)"/>
  </xsl:template>
</xsl:transform>
